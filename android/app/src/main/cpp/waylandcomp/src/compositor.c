/*
 * droiddeck-wayland - the embedded compositor of the Wayland display path.
 *
 * Clients are the Wine processes of a container (winewayland.drv) and, through them,
 * Mesa's Vulkan WSI. Each process is its own client, so a Windows virtual desktop is
 * described with banner_desktop_v1: the desktop owner marks one surface as the desktop,
 * and every process reports its top-level windows' desktop positions and the Windows
 * stacking order.
 *
 * The scene is the desktop surface at the bottom, then every mapped xdg_toplevel at its
 * reported position in stacking order, each with its subsurface tree (a game's Vulkan
 * swapchain is a subsurface of its window) and wp_viewport crop/scale applied. It is
 * redrawn once per event-loop pass after any commit or layout change, stretched to the
 * Android surface.
 *
 * Input goes to the desktop surface in desktop coordinates: the Wine server routes it to
 * the window under the pointer (or the focus window) in whichever process owns it, the
 * same as winex11's virtual desktop. Without a desktop (a client that doesn't speak
 * banner_desktop_v1) the topmost window under the pointer gets it.
 */
#define _GNU_SOURCE 1
#define _POSIX_C_SOURCE 200809L
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>
#include <stdint.h>
#include <fcntl.h>
#include <time.h>
#include <stdarg.h>
#include <errno.h>
#include <poll.h>
#include <sys/timerfd.h>
#include <dirent.h>
#include <sys/syscall.h>
#include <sys/sysmacros.h>
#include <android/log.h>
#include <wayland-server.h>

#include "xdg-shell-server-protocol.h"
#include "wlr-layer-shell-unstable-v1-server-protocol.h"
#include "linux-dmabuf-v1-server-protocol.h"
#include "sc_layer.h"
#include "ahb_swapchain.h"
#include "vk_membudget.h"
#include "viewporter-server-protocol.h"
#include "banner-desktop-v1-server-protocol.h"
#include "presentation-time-server-protocol.h"
#include "pointer-constraints-unstable-v1-server-protocol.h"
#include "relative-pointer-unstable-v1-server-protocol.h"
#include "vk_present.h"
#include "framegen_bridge.h"
#include <pthread.h>
#include "effects_chain.h"
#include "droiddeck_ext.h"
#include "droiddeck_color.h"
#include "compositor_internal.h"

#define WLOGI(...) __android_log_print(ANDROID_LOG_INFO, "DroidDeckWayland", __VA_ARGS__)
#define WLOGE(...) __android_log_print(ANDROID_LOG_ERROR, "DroidDeckWayland", __VA_ARGS__)

/* ------------------------------------------------------------------ session log
 * One readable, time-stamped file per Wayland session in Download/Wayland-logs, also
 * mirrored to logcat: which programs connect, the desktop, windows opening and closing,
 * Vulkan frames arriving, a frame-rate summary every 10 seconds, and errors. */

#define SESSION_LOG_DIR "/storage/emulated/0/Download/Wayland-logs"

static FILE *g_log;

/* Set when the app turned the session log off (TINY_WAYLAND_LOG=0, from Settings > Logs): no file is
 * created and nothing is kept back for one. Lines still reach logcat. */
static int g_log_off;

/* Lines logged before the session file exists are kept here and written into it, in order, the
 * moment it opens - the compositor runs on its own thread, so anything the app reports as that
 * thread starts (the display's HDR capability, for one) would otherwise only reach logcat. The
 * lock also serialises the file writes, which now come from the app's threads too. */
#define PRELOG_MAX 32
static pthread_mutex_t g_log_lock = PTHREAD_MUTEX_INITIALIZER;
static char *g_prelog[PRELOG_MAX];
static int g_prelog_n;

void droiddeck_log(const char *tag, const char *fmt, ...) {
    char msg[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(msg, sizeof(msg), fmt, ap);
    va_end(ap);
    WLOGI("[%s] %s", tag, msg);
    struct timespec ts;
    struct tm tm;
    clock_gettime(CLOCK_REALTIME, &ts);
    localtime_r(&ts.tv_sec, &tm);
    char line[640];
    snprintf(line, sizeof(line), "%02d:%02d:%02d.%03ld  %-9s %s\n", tm.tm_hour, tm.tm_min, tm.tm_sec,
             ts.tv_nsec / 1000000, tag, msg);
    pthread_mutex_lock(&g_log_lock);
    if (g_log) fputs(line, g_log);
    else if (!g_log_off && g_prelog_n < PRELOG_MAX) g_prelog[g_prelog_n++] = strdup(line);
    pthread_mutex_unlock(&g_log_lock);
}

static void open_session_log(void) {
    char path[256], stamp[32];
    time_t now = time(NULL);
    struct tm tm;
    FILE *f;

    /* The app's log switch (Settings > Logs) also governs this file: off means no wayland-*.log at all.
     * Anything logged before this point and held for the file is dropped. */
    const char *want = getenv("TINY_WAYLAND_LOG");
    if (want && want[0] == '0') {
        pthread_mutex_lock(&g_log_lock);
        for (int i = 0; i < g_prelog_n; i++) { free(g_prelog[i]); g_prelog[i] = NULL; }
        g_prelog_n = 0;
        g_log_off = 1;
        pthread_mutex_unlock(&g_log_lock);
        WLOGI("session log off (launch log switch is off)");
        return;
    }

    localtime_r(&now, &tm);
    strftime(stamp, sizeof(stamp), "%Y-%m-%d_%H-%M-%S", &tm);
    /* The app names the file when it has a session folder to put it in, so one session's logs sit
     * together; without that we keep our own dated file. The folder is made on the Java side. */
    const char *given = getenv("BL_WAYLAND_LOG");
    if (given && *given) {
        snprintf(path, sizeof(path), "%s", given);
    } else {
        mkdir("/storage/emulated/0/Download", 0775);
        if (mkdir(SESSION_LOG_DIR, 0775) != 0 && errno != EEXIST)
            WLOGE("can't create %s: %s", SESSION_LOG_DIR, strerror(errno));
        snprintf(path, sizeof(path), "%s/wayland-%s.log", SESSION_LOG_DIR, stamp);
    }
    if (!(f = fopen(path, "w"))) {
        WLOGE("can't open session log %s: %s", path, strerror(errno));
        return;
    }
    setvbuf(f, NULL, _IOLBF, 0);
    strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", &tm);
    fprintf(f,
            "DroidDeck Wayland session\n"
            "=========================\n"
            "Started   %s\n"
            "Display   Wayland: programs draw through the DroidDeck compositor.\n"
            "          gamescope and the desktop start their own Xwayland for X11 programs.\n"
            "Log       %s\n\n"
            "Time          Area      Event\n"
            "------------  --------  -----------------------------------------------------\n",
            stamp, path);
    /* Publish the file and flush anything logged before it existed, in one critical section, so a
     * line from another thread can never land ahead of the header or be dropped between the two. */
    pthread_mutex_lock(&g_log_lock);
    for (int i = 0; i < g_prelog_n; i++) { fputs(g_prelog[i], f); free(g_prelog[i]); g_prelog[i] = NULL; }
    g_prelog_n = 0;
    g_log = f;
    pthread_mutex_unlock(&g_log_lock);
    WLOGI("session log: %s", path);
}

/* At most ~10 lines a second for chatty events (window moves), so a drag can't flood logcat. */
static int log_budget(void) {
    static struct timespec window;
    static int used;
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    if (now.tv_sec != window.tv_sec) { window = now; used = 0; }
    return used++ < 10;
}

#ifndef BTN_LEFT
#define BTN_LEFT 0x110  /* linux/input-event-codes.h */
#endif
#ifndef BTN_RIGHT
#define BTN_RIGHT 0x111
#endif

/* Java sends pointer coordinates in this space, covering the whole output surface. */
#define INPUT_SPACE_W 1920
#define INPUT_SPACE_H 1080

static struct wl_display *g_display;

static struct client_info *g_clients;

struct client_info *client_info_of(struct wl_client *client) {
    for (struct client_info *ci = g_clients; ci; ci = ci->next)
        if (ci->client == client) return ci;
    return NULL;
}

static const char *client_name(struct wl_client *client) {
    struct client_info *ci = client_info_of(client);
    return ci ? ci->name : "a program";
}

static void on_client_destroyed(struct wl_listener *l, void *data) {
    struct client_info *ci = wl_container_of(l, ci, destroy), **pp;
    droiddeck_log("program", "disconnected: %s (pid %d)", ci->name, (int)ci->pid);
    droiddeck_color_client_gone(ci->client); /* HDR summary for a program that presented HDR (gate open only) */
    for (pp = &g_clients; *pp; pp = &(*pp)->next)
        if (*pp == ci) { *pp = ci->next; break; }
    free(ci);
}

static void on_client_created(struct wl_listener *l, void *data) {
    struct wl_client *client = data;
    struct client_info *ci = calloc(1, sizeof(*ci));
    char path[64], buf[256];
    uid_t uid; gid_t gid;
    int fd;
    ssize_t n;

    if (!ci) return;
    ci->client = client;
    wl_client_get_credentials(client, &ci->pid, &uid, &gid);
    snprintf(ci->name, sizeof(ci->name), "pid %d", (int)ci->pid);
    snprintf(path, sizeof(path), "/proc/%d/cmdline", (int)ci->pid);
    if ((fd = open(path, O_RDONLY | O_CLOEXEC)) >= 0) {
        if ((n = read(fd, buf, sizeof(buf) - 1)) > 0) {
            char *base = buf, *p;
            buf[n] = 0;  /* argv[0] only; Wine puts the Windows program path there */
            for (p = buf; *p; p++) if (*p == '\\' || *p == '/') base = p + 1;
            if (*base) snprintf(ci->name, sizeof(ci->name), "%s", base);
        }
        close(fd);
    }
    ci->destroy.notify = on_client_destroyed;
    wl_client_add_destroy_listener(client, &ci->destroy);
    ci->next = g_clients;
    g_clients = ci;
    droiddeck_log("program", "connected over Wayland: %s (pid %d)", ci->name, (int)ci->pid);
}

/* ------------------------------------------------------------------ surfaces */

enum surface_role { ROLE_NONE, ROLE_TOPLEVEL, ROLE_SUBSURFACE, ROLE_DESKTOP, ROLE_CURSOR, ROLE_LAYER };

/* zwlr_layer_surface_v1 state. Requests fill `layer_pend`; a commit makes it `layer_cur`. Plain 32-bit
 * fields only (no padding): a commit compares the two with memcmp to see whether to configure again. */
struct layer_state {
    uint32_t anchor;                        /* ZWLR_LAYER_SURFACE_V1_ANCHOR_* bits */
    int32_t zone;                           /* exclusive zone (kept; toplevels are not resized for it) */
    int32_t margin[4];                      /* top, right, bottom, left */
    uint32_t kbd;                           /* ZWLR_LAYER_SURFACE_V1_KEYBOARD_INTERACTIVITY_* */
    uint32_t width, height;                 /* requested size, 0 = decided by the compositor */
    uint32_t level;                         /* ZWLR_LAYER_SHELL_V1_LAYER_*: 0 background .. 3 overlay */
};

struct surface {
    struct wl_resource *resource;
    struct wl_list link;                    /* g_surfaces */
    int64_t last_commit_ns;                 /* previous new frame this surface committed (pacing line) */

    /* Pending state, applied on commit. */
    struct wl_resource *pending_buffer;
    struct wl_listener pending_buffer_destroy;
    int pending_attach;
    int pending_src_set, pending_dst_set;
    float pending_src[4];                   /* x, y, w, h; w < 0 = unset */
    int pending_dst[2];                     /* w, h; w < 0 = unset */
    struct wl_list pending_frames;
    struct wl_list pending_feedback;        /* wp_presentation feedback asked for before commit */

    /* Current content. */
    struct vkp_image *shm_img;              /* our copy of the last wl_shm buffer */
    int dmg_have, dmg_full;                 /* damage sent since the last commit: a rectangle / "cannot be mapped" */
    int dmg_x0, dmg_y0, dmg_x1, dmg_y1;     /* its union, in buffer pixels (valid while dmg_have) */
    int buf_transform;                      /* wl_surface.set_buffer_transform, as last set */
    struct wl_resource *dmabuf;             /* current dmabuf wl_buffer (NULL once the client destroyed it) */
    struct dmabuf_buffer *dmabuf_buf;       /* its imported image, kept until replaced or the surface goes */
    struct wl_listener dmabuf_destroy;
    int buf_w, buf_h, has_content;
    int buf_alpha;
    int opaque[4], pending_opaque[4], pending_opaque_set; /* x, y, w, h; w = 0: none */
    int src_set, dst_set;
    float src[4];
    int dst[2];
    struct wl_list frames;                  /* frame callbacks for the next redraw */
    struct wl_list feedback;                /* presentation feedback for the current content */
    int drawn;                              /* part of the last rendered scene */
    int64_t next_release_ns;                /* FPS limiter: when this surface's last buffer goes back */
    int releases_pending;                   /* FPS limiter: buffers of this surface still to be released */

    enum surface_role role;
    /* A role-less surface's last buffer, held unreleased: it may become the pointer's image
     * (wl_pointer.set_cursor after the commit, which is wlroots' order). */
    struct wl_resource *idle_buffer;
    struct wl_listener idle_buffer_destroy;
    struct wl_resource *xdg_surface, *xdg_toplevel;
    struct surface *tl_parent;              /* xdg_toplevel.set_parent: the window this one is a dialog of */
    int min_w, min_h, max_w, max_h;         /* xdg_toplevel.set_min/max_size, 0 = none */
    int buf_scale, pending_buf_scale;       /* wl_surface.set_buffer_scale; 0 = 1 / no change pending */
    struct wl_resource *viewport;

    /* Toplevel placement on the scene. A mapped layer surface reuses x, y and placed for its own
     * scene position, so the input paths that offset by them need no special case. */
    int mapped;                             /* in g_toplevels */
    struct wl_list toplevel_link;
    int x, y, placed;
    int auto_pos;                           /* no desktop: x, y were chosen by layout_toplevels (centered), not by a drag */
    uint32_t hwnd;

    /* wlr-layer-shell (see the "wlr-layer-shell" section). */
    struct wl_resource *layer_res;          /* the zwlr_layer_surface_v1, NULL once it is destroyed */
    struct wl_list layer_link;              /* g_layers[layer_cur.level] while mapped */
    struct layer_state layer_pend, layer_cur;
    int layer_configured;                   /* the configure for the current state was sent */
    int layer_mapped;                       /* in g_layers */
    char *layer_ns;                         /* the client's namespace string, for the log */

    /* Subsurface tree. */
    struct surface *parent;
    struct wl_resource *subsurface;
    struct wl_list children;                /* bottom to top */
    struct wl_list child_link;
    int sub_x, sub_y, sub_pending_x, sub_pending_y, sub_pending;
    int below_parent;
    int fullscreen;                         /* xdg_toplevel.set_fullscreen: no client decorations */
    int toplevel_committed;                 /* the toplevel's initial commit was answered */

    /* xdg_popup (menus, combo lists, tooltips): drawn as a window on top of popup_parent, placed by its positioner. */
    struct wl_resource *xdg_popup;
    struct surface *popup_parent;
    int popup_grab;                         /* xdg_popup.grab: a click outside the popup chain dismisses it */
    int pop_rel_x, pop_rel_y;               /* position inside popup_parent's window geometry */
    int wg_x, wg_y;                         /* xdg_surface.set_window_geometry origin */

    char *title;                            /* xdg_toplevel title, for the session log */
    int announced_vulkan;                   /* logged its first dmabuf frame */
    uint32_t hdr_fmt_logged;                /* HDR session: the buffer format last named in the log */
};

static struct wl_list g_surfaces;           /* every surface */
static struct wl_list g_toplevels;          /* mapped toplevels, bottom to top */
static struct wl_list g_layers[4];          /* mapped layer surfaces per layer (background..overlay), bottom to top */
static void layer_surface_commit(struct surface *s);
static void layer_surface_gone(struct surface *s);
static struct surface *layer_exclusive_focus(void);
static struct surface *g_desktop;
static uint32_t *g_zorder;                  /* last reported Windows stacking order, top first */
static size_t g_zorder_count;
static struct wl_event_source *g_render_idle, *g_frame_timer;

/* Rendering is driven by the screen's vsync (Java's Choreographer ticks, nativeVsync): one scene
 * per refresh showing the newest buffers, so the event loop is never parked in the swapchain and
 * clients get their buffers back as soon as they're replaced. Without ticks (an older app, no
 * window) a fallback timer renders instead. */
static int g_dirty;                         /* something changed since the last render */
static int64_t g_last_vsync_ns;             /* last tick, 0 = none yet */
static int64_t g_refresh_ns = 16666667;     /* measured tick interval (pacing only, never reported) */
static struct wl_event_source *g_fallback_timer;
static int g_fallback_armed;

/* FPS limiter (the in-game drawer's): frames per second, 0 = unlimited. Set from the app thread,
 * read here. Like the X11 path, which delays the "your buffer is free" notice, the limit paces
 * when a replaced buffer is released to its client, so the game itself slows to the cap. */
volatile int g_fps_limit;

/* Shortcut launches: explorer's windows (the desktop, taskbar, Start menu) aren't drawn, matching
 * the X11 renderer's unviewable "explorer.exe". They still exist for input routing. */
volatile int g_hide_shell;

/* Experimental layer mode (DROIDDECK_WAYLAND_ZERO_COPY=1 in the container's environment): a single
 * fullscreen window is shown on its own Android layer (sc_layer.c) instead of being blitted into the
 * screen swapchain. Set from the app before the compositor starts; read per frame. */
volatile int g_zero_copy = 1; /* on from launch; the file $XDG_RUNTIME_DIR/no-zero-copy turns it off (A/B) */
static int g_zero_copy_paused;        /* effects hold the layer path off (render_scene) */
static int g_zero_copy_fx_skip_said;

/* Compressed (UBWC) game buffers: zwp_linux_dmabuf_v1 advertises DRM_FORMAT_MOD_QCOM_COMPRESSED next
 * to LINEAR for every format the renderer's own driver can import that way, so Turnip's Wayland WSI
 * in the game allocates UBWC swapchain images instead of resolving each frame to a linear copy.
 * DROIDDECK_WAYLAND_UBWC=0 in the container's environment turns the advertisement off (A/B switch). Set
 * from the app before the compositor starts; read at every zwp_linux_dmabuf_v1 bind. */
volatile int g_ubwc = 1;

/* Debug (DROIDDECK_WAYLAND_NO_RENDER_NODE=1): name no DRM device in the dma-buf feedback, as a phone
 * that exposes no /dev/dri node to apps does, to reproduce its OpenGL path here. Set from the app
 * before the compositor starts. */
volatile int g_no_render_node;

/* The panel's refresh rate in mHz, from the app; wl_output advertises it so Wine's display modes
 * carry the real rate (games pick their saved 144 Hz mode, as on X11). 0 = 60 Hz. */
volatile int g_output_refresh_mhz;

/* The advertised output size: the container's screen (what the app's X server reports on X11),
 * so Wine's display-mode list stops at the desktop size. 0 = 1920x1080. */
volatile int g_output_w, g_output_h;
struct pending_release {
    struct wl_resource *buffer;
    struct wl_listener destroy;
    struct surface *surface;                /* NULL once the surface is gone */
    int64_t at_ns;
    int64_t since_ns;                       /* when the compositor let go of it (the perf line) */
    uint64_t need_serial;                   /* a frame on the GPU may still read it: held until this serial is done */
    struct wl_list link;
};
static struct wl_list g_pending_releases;
static int g_release_timer_fd = -1;
static struct wl_event_source *g_release_source;
static int g_scene_w, g_scene_h;            /* size of the last drawn scene */
static int g_scene_pub_w, g_scene_pub_h;    /* the same, for droiddeck_scene_size (read from the UI thread); 0 = nothing drawn yet */
static int g_desktop_w, g_desktop_h;        /* last size the desktop had content at */
static unsigned g_stat_frames, g_stat_dmabuf, g_stat_shm; /* since the last 10 s summary */

/* The 10 s `perf` line (on_stats_timer): where the compositor thread's time goes and how long games
 * wait for their buffers back. The driver-side times (acquire, present, fence waits) are counted in
 * vk_present.c (vkp_perf_take). Compositor thread only. */
static struct {
    unsigned ticks;                          /* screen refreshes (Choreographer ticks) */
    unsigned scenes;                         /* render_scene() calls ... */
    int64_t scene_ns, scene_max_ns;          /* ... and their wall time */
    unsigned copy_scenes;                    /* scenes drawn into the screen swapchain (the copy path) */
    unsigned releases, releases_held;        /* wl_buffer.release after a replacement; held = 1 ms or more */
    int64_t release_ns, release_max_ns;      /* replaced (or taken off the layer) -> released to the game */
} g_perf;

/* The `pacing` line (on_stats_timer) and the `hitch` lines: evidence for judder ("frames jumping") that the
 * averages of the perf line hide. Three suspects are told apart by it:
 *  - the vsync ticks (UI/Choreographer side): how long after their refresh they reached this thread, and
 *    how many refreshes went by with no tick at all;
 *  - this thread: scenes that took longer than a refresh, and the gap between consecutive scenes in refreshes
 *    (a steady game shows one number; a mix of 1 and 2 is the judder);
 *  - the game: the spread of the interval between its own frame commits (steady commits + uneven scenes =
 *    the compositor's fault, uneven commits = the game's). Compositor thread only. */
static struct {
    unsigned ticks;                          /* ticks that carried a usable frame time */
    int64_t lat_sum, lat_max;                /* tick reached this thread: now - its vsync time */
    unsigned late4, late8;                   /* ... more than 4 ms / 8 ms after it */
    unsigned missed;                         /* refreshes that went by with no tick */
    int64_t gap_max;                         /* longest tick-to-tick gap */
    unsigned scene_gap[4];                   /* scene-to-scene gap in refreshes: 1, 2, 3, 4 or more */
    unsigned overruns;                       /* scenes that took longer than a refresh */
    unsigned commits;                        /* new game frames committed */
    double cdt_sum, cdt_sq;                  /* commit interval, ms: sum, sum of squares */
    int64_t cdt_max;
    unsigned cslow;                          /* commit intervals over 1.5x their running average */
    unsigned hitches_logged;                 /* hitch lines in this 10 s window (capped) */
} g_pace;
static int64_t g_pace_prev_frame_ns;         /* previous tick's vsync time (survives the 10 s reset) */
static int64_t g_pace_prev_scene_ns;         /* vsync time of the previous scene's tick */
static double g_pace_cdt_avg_ms;             /* running average of the commit interval */
#define PACE_HITCH_CAP 10
/* Square root by Newton's method: the pacing line needs one standard deviation, not a dependency on libm. */
static double pace_sqrt(double v) {
    if (v <= 0.0) return 0.0;
    double x = v > 1.0 ? v : 1.0;
    for (int i = 0; i < 40; i++) x = 0.5 * (x + v / x);
    return x;
}

static void schedule_render(void);

static int64_t now_ns(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

/* A game got a replaced buffer back; since_ns = when the compositor let go of it (0 = not counted). */
static void perf_note_release(int64_t since_ns) {
    if (since_ns <= 0) return;
    int64_t d = now_ns() - since_ns;
    if (d < 0) d = 0;
    g_perf.releases++;
    g_perf.release_ns += d;
    if (d > g_perf.release_max_ns) g_perf.release_max_ns = d;
    if (d >= 1000000LL) g_perf.releases_held++;
}

/* ------------------------------------------------------------------ buffer release pacing */

static void pending_release_free(struct pending_release *pr) {
    if (pr->surface && pr->surface->releases_pending > 0) pr->surface->releases_pending--;
    wl_list_remove(&pr->destroy.link);
    wl_list_remove(&pr->link);
    free(pr);
}

/* A surface is going away: its queued releases still go out on time, they just stop counting. */
static void pending_releases_forget_surface(struct surface *s) {
    struct pending_release *pr;
    wl_list_for_each(pr, &g_pending_releases, link)
        if (pr->surface == s) pr->surface = NULL;
}

static void on_pending_release_buffer_destroyed(struct wl_listener *l, void *data) {
    struct pending_release *pr = wl_container_of(l, pr, destroy);
    pending_release_free(pr);
}

static void arm_release_timer(void) {
    struct pending_release *pr;
    int64_t earliest = 0;
    if (g_release_timer_fd < 0) return;
    const uint64_t done = vkp_serial_done();
    const int64_t soon = now_ns() + 1000000; /* a buffer the GPU may still read: look again in 1 ms */
    wl_list_for_each(pr, &g_pending_releases, link) {
        int64_t at = pr->at_ns;
        if (pr->need_serial > done && at < soon) at = soon;
        if (!earliest || at < earliest) earliest = at;
    }
    struct itimerspec its = {0};
    if (earliest) { its.it_value.tv_sec = earliest / 1000000000LL; its.it_value.tv_nsec = earliest % 1000000000LL; }
    timerfd_settime(g_release_timer_fd, TFD_TIMER_ABSTIME, &its, NULL);
}

static int on_release_timer(int fd, uint32_t mask, void *data) {
    struct pending_release *pr, *tmp;
    uint64_t expirations;
    int64_t now = now_ns() + 300000; /* anything due within 0.3 ms goes now */
    if (read(fd, &expirations, sizeof(expirations)) < 0 && errno != EAGAIN) return 0;
    vkp_ring_poll();
    const uint64_t done = vkp_serial_done();
    wl_list_for_each_safe(pr, tmp, &g_pending_releases, link) {
        if (pr->at_ns <= now && pr->need_serial <= done) {
            wl_buffer_send_release(pr->buffer);
            perf_note_release(pr->since_ns);
            pending_release_free(pr);
        }
    }
    wl_display_flush_clients(g_display);
    arm_release_timer();
    return 0;
}

/* Give a replaced buffer back to its client: now, or on the limiter's cadence.
 *
 * Each release takes the next slot of a per-surface cadence (one slot per interval), so a game
 * gets one buffer back per interval however fast it commits. The schedule is kept honest at both
 * ends: a slot in the past is brought to now (the game was slower than the cap, no catch-up burst
 * is owed), and it never runs further ahead than the releases actually queued - with p releases
 * still pending the new one lands at most (p + 1) intervals out, nothing pending means at most
 * one interval. Without that bound the schedule kept slots that were consumed but never
 * delivered (a swapchain rebuild destroys buffers with queued releases) or that a coarser earlier
 * limit had spaced out, and the game's first frames after that waited on empty slots. */
static void release_buffer(struct surface *s, struct wl_resource *buffer, int64_t since_ns) {
    const int limit = g_fps_limit;
    /* Without a limit of its own a game is paced to the screen. A swapchain that does not wait for
     * frame callbacks (MAILBOX, IMMEDIATE) is held back by nothing else here, so handing a replaced
     * buffer straight back let it draw as fast as the GPU allowed and everything above the refresh
     * rate was thrown away - 178 frames a second for 91 on screen, measured (WinNative, maxjivi05).
     * One release per refresh is the back-pressure X11 gives, and the screen shows the same frames
     * either way. */
    const int64_t interval = limit > 0 ? 1000000000LL / limit : g_refresh_ns;
    if (interval <= 0 || g_release_timer_fd < 0) { wl_buffer_send_release(buffer); perf_note_release(since_ns); return; }
    int64_t now = now_ns();
    int64_t at = s->next_release_ns + interval;
    int64_t latest = now + interval * (int64_t)(s->releases_pending + 1);
    if (at < now) at = now;
    if (at > latest) at = latest;
    s->next_release_ns = at;
    struct pending_release *pr = calloc(1, sizeof(*pr));
    if (!pr) { wl_buffer_send_release(buffer); perf_note_release(since_ns); return; }
    pr->buffer = buffer;
    pr->surface = s;
    pr->at_ns = at;
    pr->since_ns = since_ns;
    pr->need_serial = vkp_serial_submitted(); /* the frames on the GPU now may be reading this buffer */
    pr->destroy.notify = on_pending_release_buffer_destroyed;
    wl_resource_add_destroy_listener(buffer, &pr->destroy);
    wl_list_insert(g_pending_releases.prev, &pr->link);
    s->releases_pending++;
    arm_release_timer();
}

/* ------------------------------------------------------------------ seat state */

/* Each Wine process is a separate client with its own wl_pointer / wl_keyboard. */
struct seat_pointer { struct wl_resource *ptr; struct wl_resource *focus; };
struct seat_keyboard { struct wl_resource *kb; struct wl_resource *focus; };
struct seat_touch { struct wl_resource *touch; struct wl_resource *focus; };
#define MAX_PTRS 32
#define MAX_TOUCH_POINTS 32
static struct seat_pointer g_ptrs[MAX_PTRS];
static int g_nptrs;
static struct seat_keyboard g_kbs[MAX_PTRS];
static int g_nkbs;
/* Modifier state in the keymap's real-modifier bits (Shift=0x1, Lock=0x2, Control=0x4, Mod1=0x8,
 * Mod4=0x40). A client of the wayland backend - gamescope, labwc - takes modifiers only from
 * wl_keyboard.modifiers and ignores what a Shift key event does to its xkb state, so without this
 * every capital arrived lowercase. */
static uint32_t g_mods_depressed, g_mods_locked;
static uint32_t g_mod_keys_held; /* one bit per modifier key below, so a repeat press is harmless */
static uint8_t g_keys_down[0x300 / 8]; /* evdev keys currently down: a second press without a release is dropped */
static struct seat_touch g_touches[MAX_PTRS];
static int g_ntouches;

/* ---- the client's cursor (wl_pointer.set_cursor) -------------------------------------------
 * Not composited: under zero-copy the program's buffer goes straight to an Android layer and there
 * is nothing to composite into. The cursor surface is snapshotted here instead and the app draws it
 * as its overlay, above every present path (Bannerlator's design). What it buys: the real SHAPE -
 * labwc's resize arrows at a window's edges and corners, a text field's I-beam - and an
 * authoritative HIDE (set_cursor with a NULL surface, what a mouse-look game does).
 * wl_shm cursors (Wine, pixman) are copied directly; a GPU cursor (labwc on Vulkan/GLES, which
 * wlroots hands over as a dma-buf, usually UBWC) is read back through vkp_image_readback. */
#define CURSOR_MAX_PX (256 * 256)
static pthread_mutex_t g_cursor_lock = PTHREAD_MUTEX_INITIALIZER;
static struct surface *g_cursor_surface;     /* compositor thread only */
static struct surface *g_cursor_shown;       /* compositor thread: whose image g_cursor_px holds */
static int g_cursor_hx, g_cursor_hy;         /* hotspot, surface-local */
static uint32_t g_cursor_px[CURSOR_MAX_PX];  /* guarded by g_cursor_lock: ARGB8888 snapshot */
static uint32_t g_cursor_rb[CURSOR_MAX_PX];  /* compositor thread: GPU readback staging */
static int g_cursor_w, g_cursor_h;           /* 0 = nothing to draw */
static int g_cursor_hidden = 1;              /* the client asked for no pointer */
static int g_cursor_serial;                  /* bumped on every change; the app polls it */
static int g_cursor_decided;                 /* the client has said show or hide at least once */
static int g_cursor_default;                 /* no client owns the pointer image now: the app draws its own arrow */

/* The last image again, after a hide: the same surface set as the pointer once more with nothing
 * newly committed to it (wlroots re-sets its cursor surface each time the pointer enters). */
static void cursor_publish_shown(void) {
    pthread_mutex_lock(&g_cursor_lock);
    if (g_cursor_w > 0) { g_cursor_hidden = 0; g_cursor_default = 0; g_cursor_serial++; }  /* serial: the hotspot may be new */
    pthread_mutex_unlock(&g_cursor_lock);
}

/* Nobody owns the pointer image: the pointer left every window (empty desktop), or it just entered a window
 * whose client has not said what it wants yet. The app then draws its own arrow (snapshot serial 0) instead of
 * the last image another window set: a resize arrow from the bottom border of a window used to stay on
 * screen over the empty desktop and the taskbar. Compositor thread. */
static void cursor_publish_default(void) {
    pthread_mutex_lock(&g_cursor_lock);
    if (!g_cursor_default) { g_cursor_default = 1; g_cursor_serial++; }
    pthread_mutex_unlock(&g_cursor_lock);
}

static void cursor_publish_hidden(void) {
    pthread_mutex_lock(&g_cursor_lock);
    /* The first hide bumps the serial too: serial 0 must mean "the client has not said anything yet",
     * so the app can tell a pointer nobody asked for from one a game deliberately hid. */
    if (!g_cursor_hidden || !g_cursor_decided || g_cursor_default) { g_cursor_hidden = 1; g_cursor_serial++; }
    g_cursor_default = 0;
    g_cursor_decided = 1;
    pthread_mutex_unlock(&g_cursor_lock);
}

static void cursor_publish_pixels(const uint8_t *src, int w, int h, size_t stride, int hx, int hy) {
    if (w <= 0 || h <= 0 || (int64_t)w * h > CURSOR_MAX_PX) return;
    pthread_mutex_lock(&g_cursor_lock);
    for (int y = 0; y < h; y++)
        memcpy(&g_cursor_px[y * w], src + (size_t)y * stride, (size_t)w * 4);
    g_cursor_w = w; g_cursor_h = h;
    g_cursor_hx = hx; g_cursor_hy = hy;
    g_cursor_hidden = 0;
    g_cursor_default = 0;
    g_cursor_serial++;
    pthread_mutex_unlock(&g_cursor_lock);
}

static void cursor_publish_shm(struct wl_shm_buffer *shm, int hx, int hy) {
    int32_t w = wl_shm_buffer_get_width(shm), h = wl_shm_buffer_get_height(shm);
    int32_t stride = wl_shm_buffer_get_stride(shm);
    if (w <= 0 || h <= 0 || (int64_t)w * h > CURSOR_MAX_PX) return;
    /* libwayland only promises stride >= width; each row copied here is width * 4 bytes, so a
     * shorter stride would read past the end of the client's pool. */
    if ((int64_t)stride < (int64_t)w * 4) return;
    wl_shm_buffer_begin_access(shm);
    cursor_publish_pixels((const uint8_t *)wl_shm_buffer_get_data(shm), w, h, (size_t)stride, hx, hy);
    wl_shm_buffer_end_access(shm);
}

/* The serial alone, without the lock: the app asks on every pointer move, and the snapshot below
 * copies up to 256 KB of pixels across JNI and holds the lock the compositor thread takes to
 * change the cursor. A torn read is only a missed or an extra snapshot. */
int droiddeck_cursor_serial(void) {
    return __atomic_load_n(&g_cursor_serial, __ATOMIC_RELAXED);
}

/* Read by the app (UI thread). out = [serial, hidden, w, h, hotspotX, hotspotY, pixels...].
 * Returns the number of ints written, or 0 if out is too small. */
int droiddeck_cursor_snapshot(int *out, int cap) {
    int n = 0;
    pthread_mutex_lock(&g_cursor_lock);
    int need = 6 + ((g_cursor_hidden || g_cursor_default) ? 0 : g_cursor_w * g_cursor_h);
    if (cap >= need) {
        /* serial 0 = "no client has set a pointer image": the app draws its own arrow */
        out[0] = g_cursor_default ? 0 : g_cursor_serial; out[1] = g_cursor_default ? 0 : g_cursor_hidden;
        out[2] = g_cursor_w; out[3] = g_cursor_h;
        out[4] = g_cursor_hx; out[5] = g_cursor_hy;
        if (!g_cursor_hidden && !g_cursor_default)
            memcpy(out + 6, g_cursor_px, (size_t)g_cursor_w * g_cursor_h * 4);
        n = need;
    }
    pthread_mutex_unlock(&g_cursor_lock);
    return n;
}
struct active_touch { struct surface *surface; int pointer_fallback; };
static struct active_touch g_touch_points[MAX_TOUCH_POINTS];
static void touch_cancel_surface(struct surface *surface);
static struct surface *g_grab;              /* no-desktop fallback: surface holding the button */
static struct surface *g_key_target;        /* no-desktop fallback: last clicked surface */
static int g_swallow_release;               /* a press only dismissed a popup: its release goes nowhere */
static struct surface *g_ime_click;         /* last clicked program window: where text input goes */
static int g_input_pipe[2] = {-1, -1};
struct input_msg { int type; int p1; int p2; int p3; int p4; };

static void drag_begin(struct surface *s, int resizing, uint32_t edges);
static void drag_cancel_surface(struct surface *s);

/* Pointer constraints (zwp_pointer_constraints_v1) and relative pointers
 * (zwp_relative_pointer_manager_v1); see the "pointer constraints" section. */
struct surface;
static void constraints_surface_gone(struct surface *s);
static void constraints_surface_commit(struct surface *s);
static void constraints_pointer_gone(struct wl_resource *pointer);
static void relative_pointers_pointer_gone(struct wl_resource *pointer);
static void constraints_focus_entered(struct wl_resource *target, struct wl_client *client);

/* ------------------------------------------------------------------ dmabuf buffers */

void dmabuf_buffer_unref(struct dmabuf_buffer *b) {
    if (!b || --b->refs > 0) return;
    vkp_image_destroy(b->img);
    for (int i = 0; i < b->n_planes; i++)
        if (b->fd[i] >= 0) close(b->fd[i]);
    free(b);
}

static void dbuf_buffer_destroy_req(struct wl_client *c, struct wl_resource *r) {
    wl_resource_destroy(r);
}
const struct wl_buffer_interface dbuf_buffer_impl = {
    .destroy = dbuf_buffer_destroy_req,
};

static struct dmabuf_buffer *get_dmabuf(struct wl_resource *buffer) {
    if (buffer && wl_resource_instance_of(buffer, &wl_buffer_interface, &dbuf_buffer_impl))
        return wl_resource_get_user_data(buffer);
    return NULL;
}

/* ------------------------------------------------------------------ surface state */

static void surface_size(const struct surface *s, int *w, int *h) {
    if (s->dst_set) { *w = s->dst[0]; *h = s->dst[1]; }
    else if (s->src_set) { *w = (int)(s->src[2] + 0.5f); *h = (int)(s->src[3] + 0.5f); }
    else {
        int sc = s->buf_scale > 1 ? s->buf_scale : 1;  /* wl_surface.set_buffer_scale */
        *w = s->buf_w / sc; *h = s->buf_h / sc;
    }
}

/* "Title" (program) for the log; subsurfaces are named after the window they belong to. */
static void describe(const struct surface *s, char *out, size_t size) {
    const struct surface *w = s;
    while (w->parent) w = w->parent;
    const char *prog = client_name(wl_resource_get_client(w->resource));
    if (w->title && *w->title) snprintf(out, size, "\"%s\" (%s)", w->title, prog);
    else if (w->role == ROLE_DESKTOP) snprintf(out, size, "the desktop (%s)", prog);
    else snprintf(out, size, "window %#x (%s)", w->hwnd, prog);
}

static struct surface *toplevel_by_hwnd(uint32_t hwnd) {
    struct surface *s;
    wl_list_for_each(s, &g_toplevels, toplevel_link)
        if (s->hwnd == hwnd) return s;
    return NULL;
}

/* Reorder the mapped toplevels to match the last reported Windows z-order. Windows the
 * report doesn't mention keep their relative order below the ones it does. */
static void apply_zorder(void) {
    for (size_t i = g_zorder_count; i-- > 0;) {
        struct surface *s = toplevel_by_hwnd(g_zorder[i]);
        if (!s) continue;
        wl_list_remove(&s->toplevel_link);
        wl_list_insert(g_toplevels.prev, &s->toplevel_link);
    }
}

static void layout_toplevels(void);
static int surface_is_taskbar(const struct surface *s);
static void stack_taskbar(void);

static void map_toplevel(struct surface *s) {
    int w, h;
    if (s->mapped) return;
    s->mapped = 1;
    surface_size(s, &w, &h);
    {
        char name[160];
        describe(s, name, sizeof(name));
        droiddeck_log("window", "opened %s %dx%d at %d,%d%s", name, w, h, s->x, s->y,
                   s->placed ? "" : " (no desktop position yet)");
    }
    wl_list_insert(g_toplevels.prev, &s->toplevel_link); /* new windows start on top */
    layout_toplevels();
    if (s->auto_pos) {
        char name[160];
        describe(s, name, sizeof(name));
        droiddeck_log("window", "placed %s at %d,%d (%s)", name, s->x, s->y,
                   surface_is_taskbar(s) ? "taskbar docked at the bottom of the screen"
                   : s->tl_parent && s->tl_parent->mapped ? "centered on its parent window" : "centered on the screen");
    }
    /* Without a Wine desktop the clients are whole programs (the Linux desktop, a gamescope a
     * program on it started over it): a window that opens on top takes the keys too, as it would
     * on any desktop, rather than the one clicked last that is now underneath it. */
    if (!g_desktop && !s->xdg_popup) g_key_target = s;  /* a menu keeps the keys with its window */
    apply_zorder();
    stack_taskbar();
}

static void unmap_toplevel(struct surface *s) {
    if (!s->mapped) return;
    s->mapped = 0;
    {
        char name[160];
        describe(s, name, sizeof(name));
        droiddeck_log("window", "closed %s", name);
    }
    wl_list_remove(&s->toplevel_link);
    wl_list_init(&s->toplevel_link);
    if (g_ime_click == s) g_ime_click = NULL;
    droiddeck_text_input_refocus();
}

/* Let go of the surface's dmabuf content. paced = 1: the buffer was replaced, give it back on the
 * limiter's cadence; paced = 0: the surface is going away, give it back at once (a buffer of a
 * destroyed surface is not shown again and must not sit unreleased with the client). */
static void drop_dmabuf(struct surface *s, int paced) {
    if (s->dmabuf) {
        wl_list_remove(&s->dmabuf_destroy.link);
        /* A buffer on the zero-copy layer is the display's until SurfaceFlinger says otherwise:
         * ahb_swapchain.c releases it then. */
        if (!ahb_swapchain_defer_release(s->dmabuf_buf, s->dmabuf, s, paced)) {
            if (paced) release_buffer(s, s->dmabuf, now_ns());
            else wl_buffer_send_release(s->dmabuf);
        }
        s->dmabuf = NULL;
    }
    dmabuf_buffer_unref(s->dmabuf_buf);
    s->dmabuf_buf = NULL;
}

/* The client destroyed the wl_buffer we are showing (a swapchain rebuild): keep showing its
 * image (s->dmabuf_buf holds it) until the next commit replaces it; only the resource is gone. */
static void on_dmabuf_destroyed(struct wl_listener *l, void *data) {
    struct surface *s = wl_container_of(l, s, dmabuf_destroy);
    wl_list_remove(&s->dmabuf_destroy.link);
    s->dmabuf = NULL;
}

static void on_pending_buffer_destroyed(struct wl_listener *l, void *data) {
    struct surface *s = wl_container_of(l, s, pending_buffer_destroy);
    wl_list_remove(&s->pending_buffer_destroy.link);
    wl_list_init(&s->pending_buffer_destroy.link);
    s->pending_buffer = NULL;
}

static void fire_frames(struct wl_list *frames) {
    struct wl_resource *cb, *tmp;
    uint32_t t;
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    t = (uint32_t)(ts.tv_sec * 1000 + ts.tv_nsec / 1000000);
    wl_resource_for_each_safe(cb, tmp, frames) {
        wl_callback_send_done(cb, t);
        wl_resource_destroy(cb);
    }
}

/* Copy a committed wl_shm buffer into the surface's image and release the buffer. */
static void take_shm(struct surface *s, struct wl_shm_buffer *shm, struct wl_resource *buffer) {
    int32_t w = wl_shm_buffer_get_width(shm), h = wl_shm_buffer_get_height(shm);
    int32_t stride = wl_shm_buffer_get_stride(shm);

    if (s->shm_img && (vkp_image_width(s->shm_img) != w || vkp_image_height(s->shm_img) != h)) {
        vkp_image_destroy(s->shm_img);
        s->shm_img = NULL;
    }
    /* Our copy still holds the previous buffer's pixels, and a client's damage is relative to exactly
     * that, so only the damaged rectangle needs copying. A desktop (Xwayland over wl_shm) commits
     * constantly and used to have the whole frame - 8 MB at 1080p - copied row by row every time. A new
     * image, or damage that cannot be mapped to buffer pixels (a scaled, cropped or transformed
     * surface), or no damage at all: the whole buffer, as before. */
    const int partial = s->shm_img && s->dmg_have && !s->dmg_full;
    if (!s->shm_img) s->shm_img = vkp_image_create_shm(w, h);
    if (s->shm_img) {
        wl_shm_buffer_begin_access(shm);
        if (partial)
            vkp_image_upload_shm_rect(s->shm_img, wl_shm_buffer_get_data(shm), stride, s->dmg_x0, s->dmg_y0,
                                      s->dmg_x1 - s->dmg_x0, s->dmg_y1 - s->dmg_y0);
        else
            vkp_image_upload_shm(s->shm_img, wl_shm_buffer_get_data(shm), stride);
        wl_shm_buffer_end_access(shm);
    }
    wl_buffer_send_release(buffer);
    s->buf_w = w;
    s->buf_h = h;
    s->buf_alpha = wl_shm_buffer_get_format(shm) == WL_SHM_FORMAT_ARGB8888;
    s->has_content = s->shm_img != NULL;
    g_stat_shm++;
    struct client_info *ci = client_info_of(wl_resource_get_client(s->resource));
    if (ci && ci->asked_feedback) ci->shm_frames++;  /* since it asked for GPU buffers */
}

/* A single-pixel buffer (wl_single_pixel.c) as a 1x1 image, which the surface's viewport stretches. */
static void take_pixel(struct surface *s, const uint8_t bgra[4], struct wl_resource *buffer) {
    if (s->shm_img && (vkp_image_width(s->shm_img) != 1 || vkp_image_height(s->shm_img) != 1)) {
        vkp_image_destroy(s->shm_img);
        s->shm_img = NULL;
    }
    if (!s->shm_img) s->shm_img = vkp_image_create_shm(1, 1);
    if (s->shm_img) vkp_image_upload_shm(s->shm_img, bgra, 4);
    wl_buffer_send_release(buffer);
    s->buf_w = 1;
    s->buf_h = 1;
    s->buf_alpha = bgra[3] != 0xff;
    s->has_content = s->shm_img != NULL;
}

/* The window the app's performance HUD follows: the latest one at least as big as the last to
 * start presenting GPU frames (take_dmabuf) (X11 binds the HUD to the _MESA_DRV window and counts X presents instead). JNI upcalls. */
static struct surface *g_hud_surface;
/* When the HUD's window last presented a frame (now_ns), to let a replacement take over. */
static int64_t g_hud_last_ns;
/* That window committed a frame the screen has not drawn yet. */
static int g_hud_fresh;
static int64_t g_hud_alive_ns;   /* last commit of the HUD window, repeats included */
static uint64_t g_game_frames;   /* distinct buffers the HUD window has committed */
extern void droiddeck_on_game_surface(const char *window, const char *gpu); /* window NULL = gone */
extern void droiddeck_on_game_frame(void);
/* The program behind that window: its Linux pid (the Wayland client's credentials) and executable name
 * ("" when /proc gave none) - the app arms its CPU affinity on it (X11 does that from window events). */
extern void droiddeck_on_game_program(int pid, const char *program);

uint64_t droiddeck_game_frames(void) { return g_game_frames; }

static void take_dmabuf(struct surface *s, struct dmabuf_buffer *b, struct wl_resource *buffer) {
    /* The same wl_buffer committed again is not a new frame: it must not count as one. */
    const int repeat = s->dmabuf == buffer && s->dmabuf_buf == b;
    if (!repeat) {
        drop_dmabuf(s, 1);
        s->dmabuf = buffer;
        s->dmabuf_buf = b;
        b->refs++;
        s->dmabuf_destroy.notify = on_dmabuf_destroyed;
        wl_resource_add_destroy_listener(buffer, &s->dmabuf_destroy);
    }
    if (!b->img && !b->import_failed && b->n_planes >= 1) {
        b->img = vkp_image_from_dmabuf(b->fd[0], b->format, b->modifier, b->width, b->height,
                                       b->stride[0], b->offset[0]);
        if (b->img && g_zero_copy) sc_layer_probe_dmabuf_fd(b->fd[0]);
        if (!b->img) {
            b->import_failed = 1;
            WLOGE("dmabuf import failed (%dx%d fmt=0x%08x mod=0x%llx)", b->width, b->height,
                  b->format, (unsigned long long)b->modifier);
        }
    }
    if (s->shm_img) { vkp_image_destroy(s->shm_img); s->shm_img = NULL; }
    /* The size of the frames a window commits, when it changes after the first announcement: the
     * program rebuilt its swapchain. It earns a line of its own, because a game whose swapchain
     * came back smaller than it was is exactly what a picture suddenly filling one corner of the
     * screen looks like from here - and the two sizes are the whole of the evidence. Rare by
     * nature, so there is nothing to rate-limit. */
    if (s->announced_vulkan && s->buf_w && s->buf_h &&
        (s->buf_w != b->width || s->buf_h != b->height)) {
        char name[160];
        describe(s, name, sizeof(name));
        droiddeck_log("vulkan", "%s changed its frame size: %dx%d -> %dx%d", name,
                   s->buf_w, s->buf_h, b->width, b->height);
    }
    s->buf_w = b->width;
    s->buf_h = b->height;
    s->buf_alpha = (b->format & 0xff) == 'A';
    s->has_content = b->img != NULL;
    if (!repeat) {
        g_stat_dmabuf++;
        const int64_t cn = now_ns();
        if (s->last_commit_ns) {
            const int64_t dt = cn - s->last_commit_ns;
            if (dt > 0 && dt < 1000000000LL) { /* a pause longer than a second is not cadence */
                const double ms = (double)dt / 1e6;
                g_pace.commits++;
                g_pace.cdt_sum += ms;
                g_pace.cdt_sq += ms * ms;
                if (dt > g_pace.cdt_max) g_pace.cdt_max = dt;
                if (g_pace_cdt_avg_ms > 0.0 && ms > g_pace_cdt_avg_ms * 1.5) g_pace.cslow++;
                g_pace_cdt_avg_ms = g_pace_cdt_avg_ms > 0.0 ? g_pace_cdt_avg_ms * 0.9 + ms * 0.1 : ms;
            }
        }
        s->last_commit_ns = cn;
    }
    const int announced_now = !s->announced_vulkan;
    if (!s->announced_vulkan) {
        char name[160];
        s->announced_vulkan = 1;
        describe(s, name, sizeof(name));
        if (b->img)
            /* Imported for the copy path. Whether its frames ALSO go on the display layer without a copy
             * is decided per frame (fullscreen, zero-copy on) and counted in the 10 s lines. */
            droiddeck_log("vulkan", "%s is presenting GPU frames through Wayland: %dx%d, format %c%c%c%c, %s (%s)",
                       name, b->width, b->height, b->format & 0xff, (b->format >> 8) & 0xff,
                       (b->format >> 16) & 0xff, (b->format >> 24) & 0xff,
                       vkp_modifier_name(b->modifier),
                       ahb_swapchain_has_ahb(b) ? "gralloc buffers: can go on the display layer without a copy"
                                                : "dma-buf: copied into the screen swapchain");
        else if (ahb_swapchain_has_ahb(b))
            droiddeck_log("vulkan", "%s is presenting GPU frames through Wayland: %dx%d on its own display layer only "
                       "(gralloc buffers the compositor cannot import for the copy path)",
                       name, b->width, b->height);
        else
            droiddeck_log("error", "could not import GPU frames from %s (%dx%d, modifier %#llx)",
                       name, b->width, b->height, (unsigned long long)b->modifier);
    }
    /* The HUD follows the window whether its frames are copied or go straight to the layer: a
     * zero-copy frame the compositor never imported is still a presented game frame. A
     * program's small surfaces - gamescope's 1x1 cursor, Qt's menus and tooltips (melonDS) -
     * came after the game's and drew too rarely to count, which left the HUD on 0 fps while the
     * game ran at 60. So a new window takes the HUD only when it is at least as big (a
     * full-screen gamescope over the desktop still does), and a window gone quiet for a second
     * gives way to whatever draws next. */
    if (s != g_hud_surface && (b->img || ahb_swapchain_has_ahb(b)) &&
        (!g_hud_surface || now_ns() - g_hud_alive_ns > 1000000000LL ||
         (announced_now && (int64_t)b->width * b->height >= (int64_t)g_hud_surface->buf_w * g_hud_surface->buf_h))) {
        char name[160];
        describe(s, name, sizeof(name));
        g_hud_surface = s;
        droiddeck_on_game_surface(name, vkp_gpu_name());
        struct client_info *ci = client_info_of(wl_resource_get_client(s->resource));
        if (ci) droiddeck_on_game_program((int)ci->pid, strncmp(ci->name, "pid ", 4) ? ci->name : "");
    }
    /* HDR session (gate open): a DXVK game switches to HDR by REBUILDING its swapchain on the same
     * surface, so the one-shot line above never sees the 10-bit buffers - name every format change. */
    if (b->format != s->hdr_fmt_logged && droiddeck_color_hdr_open()) {
        char name[160];
        uint32_t af = ahb_swapchain_ahb_format(b);
        int ten = b->format == FOURCC('A', 'B', '3', '0') || b->format == FOURCC('X', 'B', '3', '0');
        describe(s, name, sizeof(name));
        droiddeck_log("color", "%s presents %dx%d buffers in %c%c%c%c (%s), %s%s%s; %s", name, b->width, b->height,
                   b->format & 0xff, (b->format >> 8) & 0xff, (b->format >> 16) & 0xff, (b->format >> 24) & 0xff,
                   ten ? "10-bit A2B10G10R10" : "8-bit", vkp_modifier_name(b->modifier),
                   af ? ", gralloc " : ", no gralloc buffer (copy path only)", af ? droiddeck_ahb_format_name(af) : "",
                   b->img ? "the compositor imported it"
                          : af ? "the compositor's driver could NOT import it (display layer only, fullscreen)"
                               : "the compositor's driver could NOT import it (nothing can show it)");
        s->hdr_fmt_logged = b->format;
    }
    /* Every buffer that reaches take_dmabuf is a presented GPU frame, so the HUD counts it.
     * Asking whether the compositor could import it, as this used to, is a question about the
     * copy path and not about whether a frame happened: a game whose buffers go straight to
     * the display layer draws on screen while the counter sat at 0.0 fps and 1000.0 ms. */
    if (s == g_hud_surface) {
        g_hud_alive_ns = now_ns();
        if (!repeat) { g_hud_last_ns = g_hud_alive_ns; g_hud_fresh = 1; g_game_frames++; droiddeck_on_game_frame(); }
    }
}

/* ---- hooks for ahb_swapchain.c (zero-copy layers) */
struct dmabuf_buffer *droiddeck_dmabuf_from_resource(struct wl_resource *buffer) { return get_dmabuf(buffer); }
int droiddeck_dmabuf_fd(const struct dmabuf_buffer *b) { return b && b->n_planes > 0 ? b->fd[0] : -1; }
void droiddeck_dmabuf_size(const struct dmabuf_buffer *b, int *w, int *h) { *w = b->width; *h = b->height; }
void **droiddeck_dmabuf_ahb_slot(struct dmabuf_buffer *b) { return &b->ahb_state; }
void droiddeck_dmabuf_ref(struct dmabuf_buffer *b) { b->refs++; }
void droiddeck_dmabuf_unref(struct dmabuf_buffer *b) { dmabuf_buffer_unref(b); }
void droiddeck_release_buffer(struct surface *s, struct wl_resource *buffer, int paced, int64_t since_ns) {
    if (paced && s) release_buffer(s, buffer, since_ns);
    else { wl_buffer_send_release(buffer); perf_note_release(since_ns); }
}
void droiddeck_surface_describe(const struct surface *s, char *out, size_t size) { describe(s, out, size); }
const struct droiddeck_color *droiddeck_surface_color(const struct surface *s) {
    return s ? droiddeck_color_of(s->resource) : NULL;
}

/* ------------------------------------------------------------------ wl_surface */

static void surface_destroy(struct wl_client *c, struct wl_resource *r) {
    wl_resource_destroy(r);
}
static void surface_attach(struct wl_client *c, struct wl_resource *r,
                           struct wl_resource *buffer, int32_t x, int32_t y) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s->pending_buffer) wl_list_remove(&s->pending_buffer_destroy.link);
    wl_list_init(&s->pending_buffer_destroy.link);
    s->pending_buffer = buffer;
    s->pending_attach = 1;
    if (buffer) {
        s->pending_buffer_destroy.notify = on_pending_buffer_destroyed;
        wl_resource_add_destroy_listener(buffer, &s->pending_buffer_destroy);
    }
}
/* Add a rectangle (buffer pixels) to the damage this commit carries; take_shm() copies only that. */
static void surface_note_damage(struct surface *s, int64_t x, int64_t y, int64_t w, int64_t h) {
    if (s->dmg_full || w <= 0 || h <= 0) return;
    int64_t x1 = x + w, y1 = y + h;
    if (x < 0) x = 0;
    if (y < 0) y = 0;
    if (x1 > INT32_MAX) x1 = INT32_MAX;
    if (y1 > INT32_MAX) y1 = INT32_MAX;
    if (x1 <= x || y1 <= y) return;
    if (!s->dmg_have) {
        s->dmg_x0 = (int)x; s->dmg_y0 = (int)y; s->dmg_x1 = (int)x1; s->dmg_y1 = (int)y1;
        s->dmg_have = 1;
        return;
    }
    if (x < s->dmg_x0) s->dmg_x0 = (int)x;
    if (y < s->dmg_y0) s->dmg_y0 = (int)y;
    if (x1 > s->dmg_x1) s->dmg_x1 = (int)x1;
    if (y1 > s->dmg_y1) s->dmg_y1 = (int)y1;
}

/* wl_surface.damage is in surface coordinates: the same pixels as the buffer's only while nothing
 * scales, crops or rotates between the two. Otherwise the commit is uploaded whole. */
static void surface_damage(struct wl_client *c, struct wl_resource *r,
                           int32_t x, int32_t y, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    if (s->buf_scale > 1 || s->pending_buf_scale > 1 || s->buf_transform != 0 ||
        s->src_set || s->pending_src_set || s->dst_set || s->pending_dst_set) {
        s->dmg_full = 1;
        return;
    }
    surface_note_damage(s, x, y, w, h);
}
static void frame_callback_destroy(struct wl_resource *r) {
    wl_list_remove(wl_resource_get_link(r));
}

/* wp_presentation: tells Mesa's Vulkan driver when a frame reached the screen or was replaced
 * before it did. Without it the driver waits for a frame callback (one per refresh) for every
 * frame, which paced games to the screen rate even in mailbox mode. */
static void feedback_resource_destroy(struct wl_resource *r) {
    wl_list_remove(wl_resource_get_link(r));
}

static void feedback_discard_all(struct wl_list *list) {
    struct wl_resource *fb, *tmp;
    wl_resource_for_each_safe(fb, tmp, list) {
        wp_presentation_feedback_send_discarded(fb);
        wl_resource_destroy(fb);
    }
}

/* The current mode's refresh interval in ns, from the rate the app read off the display. */
static uint32_t nominal_refresh_ns(void) {
    int mhz = g_output_refresh_mhz;
    if (mhz <= 0) mhz = 60000;
    return (uint32_t)(1000000000000LL / (int64_t)mhz);
}

static int64_t g_tick_vsync_ns;   /* frame time of the vsync tick that started the current scene */

/* The presentation time reported to clients: the vsync tick's own time when this scene was drawn within
 * one refresh of it (steady pacing for games that read presentation-time), else the render time. */
static int64_t presented_ns(int64_t render_ns) {
    if (!g_tick_vsync_ns || render_ns - g_last_vsync_ns > (int64_t)nominal_refresh_ns() ||
        render_ns < g_tick_vsync_ns)
        return render_ns;
    return g_tick_vsync_ns;
}

static void feedback_present_all(struct wl_list *list, int64_t t) {
    struct wl_resource *fb, *tmp;
    uint64_t sec = (uint64_t)(t / 1000000000LL);
    uint32_t nsec = (uint32_t)(t % 1000000000LL);
    wl_resource_for_each_safe(fb, tmp, list) {
        /* The protocol's "refresh" is the NOMINAL interval of the current mode, a constant - not
         * the interval this frame happened to take. Reporting the measured average instead makes a
         * variable-refresh panel look like a mode change on every frame: gamescope re-derives its
         * pacing each time ("Changed refresh to: 119.2 ... 121.4hz", 826 times in a minute on a
         * Galaxy Z Fold, none on a fixed-refresh device). Report the panel's rate, which the app
         * gives us and wl_output already advertises. */
        wp_presentation_feedback_send_presented(fb, (uint32_t)(sec >> 32), (uint32_t)sec, nsec,
                                                nominal_refresh_ns(), 0, 0,
                                                WP_PRESENTATION_FEEDBACK_KIND_VSYNC);
        wl_resource_destroy(fb);
    }
}

static void presentation_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void presentation_feedback(struct wl_client *c, struct wl_resource *r,
                                  struct wl_resource *surface, uint32_t id) {
    struct surface *s = wl_resource_get_user_data(surface);
    struct wl_resource *fb = wl_resource_create(c, &wp_presentation_feedback_interface,
                                                wl_resource_get_version(r), id);
    if (!fb) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(fb, NULL, NULL, feedback_resource_destroy);
    if (!s) { wp_presentation_feedback_send_discarded(fb); wl_resource_destroy(fb); return; }
    wl_list_insert(s->pending_feedback.prev, wl_resource_get_link(fb));
}
static const struct wp_presentation_interface presentation_impl = {
    .destroy = presentation_destroy,
    .feedback = presentation_feedback,
};
static void bind_presentation(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wp_presentation_interface, ver, id);
    if (!r) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(r, &presentation_impl, NULL, NULL);
    wp_presentation_send_clock_id(r, CLOCK_MONOTONIC);
}
static void surface_frame(struct wl_client *c, struct wl_resource *r, uint32_t cb) {
    struct surface *s = wl_resource_get_user_data(r);
    struct wl_resource *callback = wl_resource_create(c, &wl_callback_interface, 1, cb);
    if (!callback) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(callback, NULL, NULL, frame_callback_destroy);
    wl_list_insert(s->pending_frames.prev, wl_resource_get_link(callback));
}
/* The bounding box serves pointer confinement. The exact flag also tells opaque-region handling
 * whether the bounding box itself is the whole region. */
struct region { int set, exact; int x, y, w, h; };

/* A wl_surface's opaque region is pending until its next commit. An exact region that covers
 * the surface lets the blit path keep handling an otherwise alpha-capable buffer. */
static void surface_set_opaque(struct wl_client *c, struct wl_resource *r,
                               struct wl_resource *region) {
    struct surface *s = wl_resource_get_user_data(r);
    struct region *rg = region ? wl_resource_get_user_data(region) : NULL;
    memset(s->pending_opaque, 0, sizeof(s->pending_opaque));
    s->pending_opaque_set = 1;
    if (rg && rg->set && rg->exact) {
        s->pending_opaque[0] = rg->x;
        s->pending_opaque[1] = rg->y;
        s->pending_opaque[2] = rg->w;
        s->pending_opaque[3] = rg->h;
    }
    struct client_info *ci = client_info_of(c);
    if (ci) ci->declares_opaque = 1;
}
static void surface_set_input(struct wl_client *c, struct wl_resource *r,
                              struct wl_resource *region) {}

static void send_toplevel_configure(struct surface *s);
static void popup_sync(struct surface *s);

/* The pointer image from a cursor surface's buffer: wl_shm is copied, a dma-buf (labwc on a GPU
 * renderer) is read back once the client's render into it is done - its implicit fence, as the
 * zero-copy path waits for it (ahb_swapchain_present). */
static void cursor_publish_buffer(struct surface *s, struct wl_resource *buffer) {
    struct dmabuf_buffer *db = get_dmabuf(buffer);
    struct wl_shm_buffer *shm = db ? NULL : wl_shm_buffer_get(buffer);
    if (shm) {
        cursor_publish_shm(shm, g_cursor_hx, g_cursor_hy);
    } else if (db && db->n_planes >= 1 && db->width > 0 && db->height > 0 &&
               (int64_t)db->width * db->height <= CURSOR_MAX_PX) {
        if (!db->img && !db->import_failed) {
            db->img = vkp_image_from_dmabuf(db->fd[0], db->format, db->modifier, db->width, db->height,
                                            db->stride[0], db->offset[0]);
            if (!db->img) db->import_failed = 1;
        }
        if (!db->img) return;
        struct pollfd p = {.fd = db->fd[0], .events = POLLIN};
        int r;
        do { r = poll(&p, 1, 100); } while (r < 0 && errno == EINTR);
        if (vkp_image_readback(db->img, g_cursor_rb, CURSOR_MAX_PX) != 0) return;
        cursor_publish_pixels((const uint8_t *)g_cursor_rb, db->width, db->height,
                              (size_t)db->width * 4, g_cursor_hx, g_cursor_hy);
    } else {
        return;
    }
    g_cursor_shown = s;
}

static void on_idle_buffer_destroyed(struct wl_listener *l, void *data) {
    struct surface *s = wl_container_of(l, s, idle_buffer_destroy);
    wl_list_remove(&s->idle_buffer_destroy.link);
    wl_list_init(&s->idle_buffer_destroy.link);
    s->idle_buffer = NULL;
}

/* Only what could be a pointer image is held; anything larger goes straight back. */
static void surface_hold_idle(struct surface *s, struct wl_resource *buffer) {
    struct dmabuf_buffer *db = get_dmabuf(buffer);
    struct wl_shm_buffer *shm = db ? NULL : wl_shm_buffer_get(buffer);
    int64_t px = db ? (int64_t)db->width * db->height
               : shm ? (int64_t)wl_shm_buffer_get_width(shm) * wl_shm_buffer_get_height(shm) : 0;
    if (px > CURSOR_MAX_PX && db) {
        /* A GPU frame (not a pointer image) committed on a surface that has no role: Wine's client surface
         * after its parent window surface was destroyed or its wl_subsurface detached. It is never drawn, and
         * handing the buffer straight back gave the game no back-pressure at all: its acquire never waited,
         * its FPS counter ran to tens of thousands and the GPU queue grew without bound (memory climbed
         * until the compositor's own fences starved: "Throttling EGL Production: fence ... didn't signal in
         * 3000 ms"). Give it back on the same cadence as a drawn surface: one buffer per refresh, and not
         * before the GPU frames submitted so far are done (release_buffer). */
        static const struct surface *s_logged;
        if (s_logged != s) {
            char name[160];
            s_logged = s;
            describe(s, name, sizeof(name));
            droiddeck_log("vulkan", "%s commits %dx%d GPU frames on a surface without a role: not drawn, buffers "
                       "given back paced to the refresh", name, db->width, db->height);
        }
        release_buffer(s, buffer, now_ns());
        return;
    }
    if (px <= 0 || px > CURSOR_MAX_PX) { wl_buffer_send_release(buffer); return; }
    s->idle_buffer = buffer;
    s->idle_buffer_destroy.notify = on_idle_buffer_destroyed;
    wl_resource_add_destroy_listener(buffer, &s->idle_buffer_destroy);
}

/* Lets go of the held buffer; release = give it back to the client (not while it is going away). */
static struct wl_resource *surface_take_idle(struct surface *s) {
    struct wl_resource *buffer = s->idle_buffer;
    if (!buffer) return NULL;
    wl_list_remove(&s->idle_buffer_destroy.link);
    wl_list_init(&s->idle_buffer_destroy.link);
    s->idle_buffer = NULL;
    return buffer;
}

static void surface_drop_idle(struct surface *s) {
    struct wl_resource *buffer = surface_take_idle(s);
    if (buffer) wl_buffer_send_release(buffer);
}

static void surface_commit(struct wl_client *c, struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    struct surface *child;

    /* xdg-shell: the initial commit of a toplevel is answered with a configure. One is also sent
     * at get_toplevel, which Wine's driver has always had; a client that waits for the reply to its
     * commit on a queue of its own (wlroots' Wayland backend - the desktop's labwc) can read that
     * early one onto the wrong queue and would wait for ever. */
    if (s->xdg_toplevel && !s->toplevel_committed) {
        s->toplevel_committed = 1;
        send_toplevel_configure(s);
    }

    if (s->pending_src_set) {
        s->src_set = s->pending_src[2] > 0;
        memcpy(s->src, s->pending_src, sizeof(s->src));
        s->pending_src_set = 0;
    }
    if (s->pending_dst_set) {
        s->dst_set = s->pending_dst[0] > 0;
        memcpy(s->dst, s->pending_dst, sizeof(s->dst));
        s->pending_dst_set = 0;
    }
    if (s->pending_opaque_set) {
        memcpy(s->opaque, s->pending_opaque, sizeof(s->opaque));
        s->pending_opaque_set = 0;
    }
    if (s->pending_buf_scale) {
        s->buf_scale = s->pending_buf_scale;
        s->pending_buf_scale = 0;
    }

    if (s->pending_attach) {
        struct wl_resource *buffer = s->pending_buffer;
        struct dmabuf_buffer *db = get_dmabuf(buffer);
        struct wl_shm_buffer *shm = buffer && !db ? wl_shm_buffer_get(buffer) : NULL;
        uint8_t pixel[4];

        /* The previous content is replaced before reaching the screen. */
        feedback_discard_all(&s->feedback);

        if (buffer) {
            wl_list_remove(&s->pending_buffer_destroy.link);
            wl_list_init(&s->pending_buffer_destroy.link);
        }
        s->pending_buffer = NULL;
        s->pending_attach = 0;

        surface_drop_idle(s);  /* replaced, whatever the surface is now */
        if (s->role == ROLE_CURSOR && s != g_cursor_surface) {
            /* A cursor surface that is not the pointer's current image (its client no longer holds the pointer,
             * or set another surface / none): Wine runs several Wayland clients per prefix (explorer.exe,
             * conhost.exe, the game), and each keeps updating its own cursor surface in the background.
             * Publishing those commits overwrote or hid the image of the client the pointer is really over,
             * so the pointer vanished. Keep the buffer for a set_cursor to come, as for a role-less surface. */
            if (buffer) surface_hold_idle(s, buffer);
        } else if (s->role == ROLE_CURSOR) {
            /* The client's pointer image, copied out for the app's overlay (see cursor_publish_*)
             * rather than composited, so it survives the zero-copy and HDR layer paths. */
            if (!buffer) {
                cursor_publish_hidden();  /* wlroots clears its cursor surface to hide the pointer */
            } else {
                cursor_publish_buffer(s, buffer);
                wl_buffer_send_release(buffer);
            }
        } else if (s->role == ROLE_NONE) {
            /* Role-less surface: never drawn, but its buffer is kept for a set_cursor to come. */
            if (buffer) surface_hold_idle(s, buffer);
        } else if (db) {
            take_dmabuf(s, db, buffer);
        } else if (shm) {
            drop_dmabuf(s, 1);
            take_shm(s, shm, buffer);
        } else if (single_pixel_buffer_get(buffer, pixel)) {
            drop_dmabuf(s, 1);
            take_pixel(s, pixel, buffer);
        } else {
            drop_dmabuf(s, 1);
            s->has_content = 0;
            if (buffer) wl_buffer_send_release(buffer);
        }
    }

    s->dmg_have = s->dmg_full = 0; /* damage is per commit */

    /* Subsurface positions are applied when the parent commits. */
    wl_list_for_each(child, &s->children, child_link) {
        if (child->sub_pending) {
            child->sub_x = child->sub_pending_x;
            child->sub_y = child->sub_pending_y;
            child->sub_pending = 0;
        }
    }

    wl_list_insert_list(s->frames.prev, &s->pending_frames);
    wl_list_init(&s->pending_frames);
    wl_list_insert_list(s->feedback.prev, &s->pending_feedback);
    wl_list_init(&s->pending_feedback);
    constraints_surface_commit(s);
    droiddeck_color_commit(s->resource); /* wp_color_management_surface_v1 state (returns at once when HDR is off) */

    if (s->role == ROLE_TOPLEVEL && s->xdg_popup) {
        popup_sync(s);
        if (s->has_content) map_toplevel(s);
        else unmap_toplevel(s);
    } else if (s->role == ROLE_TOPLEVEL && s->xdg_toplevel) {
        if (s->has_content) map_toplevel(s);
        else unmap_toplevel(s);
    }
    if (s->role == ROLE_LAYER) layer_surface_commit(s);
    schedule_render();
}
static void surface_set_buffer_transform(struct wl_client *c, struct wl_resource *r, int32_t t) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) s->buf_transform = t; /* not applied by this compositor; only keeps surface_damage() honest */
}
static void surface_set_buffer_scale(struct wl_client *c, struct wl_resource *r, int32_t scale) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    if (scale < 1) {
        wl_resource_post_error(r, WL_SURFACE_ERROR_INVALID_SCALE, "buffer scale %d is not positive", (int)scale);
        return;
    }
    s->pending_buf_scale = scale;  /* double-buffered: applied on commit */
}
static void surface_damage_buffer(struct wl_client *c, struct wl_resource *r,
                                  int32_t x, int32_t y, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) surface_note_damage(s, x, y, w, h); /* already in buffer pixels */
}
static void surface_offset(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y) {}

static const struct wl_surface_interface surface_impl = {
    .destroy = surface_destroy,
    .attach = surface_attach,
    .damage = surface_damage,
    .frame = surface_frame,
    .set_opaque_region = surface_set_opaque,
    .set_input_region = surface_set_input,
    .commit = surface_commit,
    .set_buffer_transform = surface_set_buffer_transform,
    .set_buffer_scale = surface_set_buffer_scale,
    .damage_buffer = surface_damage_buffer,
    .offset = surface_offset,
};

static void detach_from_parent(struct surface *s) {
    if (!s->parent) return;
    wl_list_remove(&s->child_link);
    wl_list_init(&s->child_link);
    s->parent = NULL;
}

static void surface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    struct surface *child, *tmp;
    struct wl_resource *cb, *cbtmp;

    if (!s) return;
    for (int i = 0; i < g_nptrs; i++) if (g_ptrs[i].focus == r) g_ptrs[i].focus = NULL;
    for (int i = 0; i < g_nkbs; i++) if (g_kbs[i].focus == r) g_kbs[i].focus = NULL;
    touch_cancel_surface(s);
    drag_cancel_surface(s);
    {
        struct surface *o;
        wl_list_for_each(o, &g_surfaces, link) {
            if (o->tl_parent == s) o->tl_parent = NULL;
            if (o->popup_parent == s) o->popup_parent = NULL;
        }
    }
    if (g_cursor_surface == s) { g_cursor_surface = NULL; cursor_publish_hidden(); }
    if (g_cursor_shown == s) g_cursor_shown = NULL;
    surface_take_idle(s);
    if (g_grab == s) g_grab = NULL;
    if (g_key_target == s) g_key_target = NULL;
    if (g_ime_click == s) g_ime_click = NULL;
    droiddeck_text_input_surface_gone(r);
    if (g_desktop == s) { g_desktop = NULL; droiddeck_log("desktop", "the desktop closed"); }
    if (g_hud_surface == s) { g_hud_surface = NULL; droiddeck_on_game_surface(NULL, NULL); }
    constraints_surface_gone(s);
    layer_surface_gone(s);

    unmap_toplevel(s);
    detach_from_parent(s);
    wl_list_for_each_safe(child, tmp, &s->children, child_link) {
        wl_list_remove(&child->child_link);
        wl_list_init(&child->child_link);
        child->parent = NULL;
    }
    if (s->pending_buffer) wl_list_remove(&s->pending_buffer_destroy.link);
    pending_releases_forget_surface(s);
    drop_dmabuf(s, 0);
    ahb_swapchain_surface_gone(s);
    vkp_image_destroy(s->shm_img);
    wl_resource_for_each_safe(cb, cbtmp, &s->pending_frames) wl_resource_destroy(cb);
    wl_resource_for_each_safe(cb, cbtmp, &s->frames) wl_resource_destroy(cb);
    feedback_discard_all(&s->pending_feedback);
    feedback_discard_all(&s->feedback);
    if (s->viewport) wl_resource_set_user_data(s->viewport, NULL);
    if (s->subsurface) wl_resource_set_user_data(s->subsurface, NULL);
    if (s->xdg_surface) wl_resource_set_user_data(s->xdg_surface, NULL);
    if (s->xdg_toplevel) wl_resource_set_user_data(s->xdg_toplevel, NULL);
    if (s->xdg_popup) wl_resource_set_user_data(s->xdg_popup, NULL);
    wl_list_remove(&s->link);
    free(s->title);
    free(s);
    schedule_render();
}

/* ------------------------------------------------------------------ wl_region */

static void region_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void region_add(struct wl_client *c, struct wl_resource *r,
                       int32_t x, int32_t y, int32_t w, int32_t h) {
    struct region *rg = wl_resource_get_user_data(r);
    if (!rg || w <= 0 || h <= 0) return;
    if (!rg->set) { rg->x = x; rg->y = y; rg->w = w; rg->h = h; rg->set = rg->exact = 1; return; }
    long long x2 = (long long)rg->x + rg->w, y2 = (long long)rg->y + rg->h;
    long long nx2 = (long long)x + w, ny2 = (long long)y + h;
    int inside = x >= rg->x && y >= rg->y && nx2 <= x2 && ny2 <= y2;
    int around = x <= rg->x && y <= rg->y && nx2 >= x2 && ny2 >= y2;
    if (!inside && !around) rg->exact = 0;
    if (nx2 > x2) x2 = nx2;
    if (ny2 > y2) y2 = ny2;
    if (x < rg->x) rg->x = x;
    if (y < rg->y) rg->y = y;
    rg->w = (int)(x2 - rg->x > INT32_MAX ? INT32_MAX : x2 - rg->x);
    rg->h = (int)(y2 - rg->y > INT32_MAX ? INT32_MAX : y2 - rg->y);
}
static void region_subtract(struct wl_client *c, struct wl_resource *r,
                            int32_t x, int32_t y, int32_t w, int32_t h) {
    struct region *rg = wl_resource_get_user_data(r);
    if (rg && w > 0 && h > 0) rg->exact = 0;
}
static void region_resource_destroy(struct wl_resource *r) { free(wl_resource_get_user_data(r)); }
static const struct wl_region_interface region_impl = {
    .destroy = region_destroy,
    .add = region_add,
    .subtract = region_subtract,
};

/* ------------------------------------------------------------------ wl_compositor */

static void compositor_create_surface(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct surface *s = calloc(1, sizeof(*s));
    if (!s) { wl_client_post_no_memory(c); return; }
    s->resource = wl_resource_create(c, &wl_surface_interface, wl_resource_get_version(r), id);
    if (!s->resource) { free(s); wl_client_post_no_memory(c); return; }
    wl_list_init(&s->pending_frames);
    wl_list_init(&s->frames);
    wl_list_init(&s->pending_feedback);
    wl_list_init(&s->feedback);
    wl_list_init(&s->children);
    wl_list_init(&s->child_link);
    wl_list_init(&s->toplevel_link);
    wl_list_init(&s->layer_link);
    wl_list_init(&s->pending_buffer_destroy.link);
    wl_list_init(&s->idle_buffer_destroy.link);
    wl_list_insert(&g_surfaces, &s->link);
    wl_resource_set_implementation(s->resource, &surface_impl, s, surface_resource_destroy);
}
static void compositor_create_region(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *reg = wl_resource_create(c, &wl_region_interface, 1, id);
    if (!reg) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(reg, &region_impl, calloc(1, sizeof(struct region)),
                                   region_resource_destroy);
}
static const struct wl_compositor_interface compositor_impl = {
    .create_surface = compositor_create_surface,
    .create_region = compositor_create_region,
};
static void bind_compositor(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_compositor_interface, ver, id);
    wl_resource_set_implementation(r, &compositor_impl, NULL, NULL);
}

/* --------------------------------------------------------------- wl_subcompositor
 * winewayland puts a window's Vulkan/GL swapchain in a subsurface over the window. */

static void subsurface_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void subsurface_set_position(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->sub_pending_x = x;
    s->sub_pending_y = y;
    s->sub_pending = 1;
}
static void restack_child(struct surface *s, struct surface *sibling, int above) {
    if (!s || !s->parent || !sibling) return;
    if (sibling == s->parent) {
        /* Relative to the parent: directly above it or directly below it. */
        s->below_parent = !above;
        wl_list_remove(&s->child_link);
        if (above) wl_list_insert(&s->parent->children, &s->child_link);
        else wl_list_insert(s->parent->children.prev, &s->child_link);
    } else if (sibling->parent == s->parent) {
        s->below_parent = sibling->below_parent;
        wl_list_remove(&s->child_link);
        if (above) wl_list_insert(&sibling->child_link, &s->child_link);
        else wl_list_insert(sibling->child_link.prev, &s->child_link);
    }
    schedule_render();
}
static void subsurface_place_above(struct wl_client *c, struct wl_resource *r,
                                   struct wl_resource *sibling) {
    restack_child(wl_resource_get_user_data(r), wl_resource_get_user_data(sibling), 1);
}
static void subsurface_place_below(struct wl_client *c, struct wl_resource *r,
                                   struct wl_resource *sibling) {
    restack_child(wl_resource_get_user_data(r), wl_resource_get_user_data(sibling), 0);
}
static void subsurface_set_sync(struct wl_client *c, struct wl_resource *r) {}
static void subsurface_set_desync(struct wl_client *c, struct wl_resource *r) {}
static const struct wl_subsurface_interface subsurface_impl = {
    .destroy = subsurface_destroy,
    .set_position = subsurface_set_position,
    .place_above = subsurface_place_above,
    .place_below = subsurface_place_below,
    .set_sync = subsurface_set_sync,
    .set_desync = subsurface_set_desync,
};
static void subsurface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    detach_from_parent(s);
    s->subsurface = NULL;
    s->role = ROLE_NONE;
    s->has_content = 0;
    drop_dmabuf(s, 1);
    schedule_render();
}

static void subcompositor_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void subcompositor_get_subsurface(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                         struct wl_resource *surface, struct wl_resource *parent) {
    struct surface *s = wl_resource_get_user_data(surface);
    struct surface *p = wl_resource_get_user_data(parent);
    struct wl_resource *sub = wl_resource_create(c, &wl_subsurface_interface, wl_resource_get_version(r), id);
    if (!sub) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(sub, &subsurface_impl, s, subsurface_resource_destroy);
    if (!s || !p || s == p) return;
    detach_from_parent(s);
    s->role = ROLE_SUBSURFACE;
    s->subsurface = sub;
    s->parent = p;
    s->below_parent = 0;
    s->sub_x = s->sub_y = 0;
    wl_list_insert(p->children.prev, &s->child_link); /* new subsurfaces go on top */
}
static const struct wl_subcompositor_interface subcompositor_impl = {
    .destroy = subcompositor_destroy,
    .get_subsurface = subcompositor_get_subsurface,
};
static void bind_subcompositor(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_subcompositor_interface, ver, id);
    wl_resource_set_implementation(r, &subcompositor_impl, NULL, NULL);
}

/* ---------------------------------------------------------------- wp_viewporter
 * winewayland crops window buffers to the window size and scales swapchains to the
 * client area with viewports, so they must be honoured for things to line up. */

static void viewport_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void viewport_set_source(struct wl_client *c, struct wl_resource *r,
                                wl_fixed_t x, wl_fixed_t y, wl_fixed_t w, wl_fixed_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->pending_src[0] = (float)wl_fixed_to_double(x);
    s->pending_src[1] = (float)wl_fixed_to_double(y);
    s->pending_src[2] = w == wl_fixed_from_int(-1) ? -1.0f : (float)wl_fixed_to_double(w);
    s->pending_src[3] = h == wl_fixed_from_int(-1) ? -1.0f : (float)wl_fixed_to_double(h);
    s->pending_src_set = 1;
}
static void viewport_set_destination(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->pending_dst[0] = w;
    s->pending_dst[1] = h;
    s->pending_dst_set = 1;
}
static const struct wp_viewport_interface viewport_impl = {
    .destroy = viewport_destroy,
    .set_source = viewport_set_source,
    .set_destination = viewport_set_destination,
};
static void viewport_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->viewport = NULL;
    s->pending_src[2] = -1.0f; s->pending_src_set = 1;
    s->pending_dst[0] = -1; s->pending_dst_set = 1;
}

static void viewporter_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void viewporter_get_viewport(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                    struct wl_resource *surface) {
    struct surface *s = wl_resource_get_user_data(surface);
    struct wl_resource *vp = wl_resource_create(c, &wp_viewport_interface, wl_resource_get_version(r), id);
    if (!vp) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(vp, &viewport_impl, s, viewport_resource_destroy);
    if (s) s->viewport = vp;
}
static const struct wp_viewporter_interface viewporter_impl = {
    .destroy = viewporter_destroy,
    .get_viewport = viewporter_get_viewport,
};
static void bind_viewporter(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wp_viewporter_interface, ver, id);
    wl_resource_set_implementation(r, &viewporter_impl, NULL, NULL);
}

/* ------------------------------------------------------------------ xdg_shell */

static void xdg_toplevel_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
/* A dialog belongs to a window: raising the window raises the dialog with it (raise_toplevel). */
static void xdg_toplevel_set_parent(struct wl_client *c, struct wl_resource *r, struct wl_resource *parent) {
    struct surface *s = wl_resource_get_user_data(r);
    struct surface *p = parent ? wl_resource_get_user_data(parent) : NULL;
    int depth = 0;
    if (!s) return;
    for (struct surface *q = p; q; q = q->tl_parent)
        if (q == s || ++depth > 16) return;  /* no cycles */
    s->tl_parent = p;
}
static void xdg_toplevel_set_title(struct wl_client *c, struct wl_resource *r, const char *title) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    /* A window already on screen being renamed is something else taking it over: gamescope keeps
     * one toplevel and retitles it as the game takes the screen. Unlogged, that left the log
     * showing a window "closed" under a name it had never been logged as opening - which reads
     * like a missing event and is really a rename. A title set before the window is mapped needs
     * no line: the "opened" line carries it. */
    int announce = s->mapped && title && *title && (!s->title || strcmp(s->title, title) != 0);
    char before[160];
    if (announce) describe(s, before, sizeof(before));
    free(s->title);
    s->title = title ? strdup(title) : NULL;
    if (announce) {
        char after[160];
        describe(s, after, sizeof(after));
        droiddeck_log("window", "renamed %s -> %s", before, after);
    }
}
static void xdg_toplevel_set_app_id(struct wl_client *c, struct wl_resource *r, const char *id) {}
static void xdg_toplevel_show_menu(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat,
                                   uint32_t serial, int32_t x, int32_t y) {}
/* The client wants to drag the window (Wine does it from its title bar): the compositor takes the
 * pointer until the button is let go (drag_begin / drag_update / drag_end, pointer section). */
static void xdg_toplevel_move(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat,
                              uint32_t serial) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) drag_begin(s, 0, 0);
}
static void xdg_toplevel_resize(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat,
                                uint32_t serial, uint32_t edges) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s && edges) drag_begin(s, 1, edges);
}
static void xdg_toplevel_set_max_size(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) { s->max_w = w > 0 ? w : 0; s->max_h = h > 0 ? h : 0; }
}
static void xdg_toplevel_set_min_size(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) { s->min_w = w > 0 ? w : 0; s->min_h = h > 0 ? h : 0; }
}
static void xdg_toplevel_noop(struct wl_client *c, struct wl_resource *r) {}
/* The output's size; active, and fullscreen when asked. gamescope waits for the fullscreen
 * state before it drops its libdecor frame, and never draws until it arrives; it was told the
 * same size on its command line. A nested wlroots compositor (labwc) has no other way to learn
 * it: given 0x0 it opens its default 1280x720 and the whole desktop is upscaled from that. */
static void send_toplevel_configure(struct surface *s) {
    struct wl_array states;
    wl_array_init(&states);
    uint32_t *st = wl_array_add(&states, sizeof(uint32_t));
    *st = XDG_TOPLEVEL_STATE_ACTIVATED;
    if (s->fullscreen) {
        st = wl_array_add(&states, sizeof(uint32_t));
        *st = XDG_TOPLEVEL_STATE_FULLSCREEN;
    }
    /* Without a Wine desktop a dialog (xdg_toplevel.set_parent: Qt's Configure window, a GTK message box) is
     * told 0x0, "pick your own size": forced to the output's size it covered the window it belongs to
     * completely and could not be told apart from it. */
    const int own_size = !g_desktop && s->tl_parent && !s->fullscreen;
    xdg_toplevel_send_configure(s->xdg_toplevel, !own_size && g_output_w > 0 ? g_output_w : 0,
                                !own_size && g_output_h > 0 ? g_output_h : 0, &states);
    wl_array_release(&states);
    xdg_surface_send_configure(s->xdg_surface, wl_display_next_serial(g_display));
}
/* A configure for an interactive resize: this size, activated, and resizing while the button is down
 * (Wine only follows a configure's size for a window the compositor is resizing). */
static void send_toplevel_configure_sized(struct surface *s, int w, int h, int resizing) {
    struct wl_array states;
    wl_array_init(&states);
    uint32_t *st = wl_array_add(&states, sizeof(uint32_t));
    *st = XDG_TOPLEVEL_STATE_ACTIVATED;
    if (resizing) {
        st = wl_array_add(&states, sizeof(uint32_t));
        *st = XDG_TOPLEVEL_STATE_RESIZING;
    }
    xdg_toplevel_send_configure(s->xdg_toplevel, w, h, &states);
    wl_array_release(&states);
    xdg_surface_send_configure(s->xdg_surface, wl_display_next_serial(g_display));
}
static void xdg_toplevel_set_fullscreen(struct wl_client *c, struct wl_resource *r,
                                        struct wl_resource *output) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s || !s->xdg_surface || !s->xdg_toplevel || s->fullscreen) return;
    s->fullscreen = 1;
    send_toplevel_configure(s);
}
static void xdg_toplevel_unset_fullscreen(struct wl_client *c, struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s || !s->xdg_surface || !s->xdg_toplevel || !s->fullscreen) return;
    s->fullscreen = 0;
    send_toplevel_configure(s);
}
static const struct xdg_toplevel_interface xdg_toplevel_impl = {
    .destroy = xdg_toplevel_destroy_req,
    .set_parent = xdg_toplevel_set_parent,
    .set_title = xdg_toplevel_set_title,
    .set_app_id = xdg_toplevel_set_app_id,
    .show_window_menu = xdg_toplevel_show_menu,
    .move = xdg_toplevel_move,
    .resize = xdg_toplevel_resize,
    .set_max_size = xdg_toplevel_set_max_size,
    .set_min_size = xdg_toplevel_set_min_size,
    .set_maximized = xdg_toplevel_noop,
    .unset_maximized = xdg_toplevel_noop,
    .set_fullscreen = xdg_toplevel_set_fullscreen,
    .unset_fullscreen = xdg_toplevel_unset_fullscreen,
    .set_minimized = xdg_toplevel_noop,
};
static void xdg_toplevel_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->xdg_toplevel = NULL;
    s->toplevel_committed = 0;
    s->tl_parent = NULL;
    drag_cancel_surface(s);
    unmap_toplevel(s);
    s->placed = 0;
    s->auto_pos = 0;
    s->hwnd = 0;
    schedule_render();
}

static void xdg_surface_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void xdg_surface_get_toplevel(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct surface *s = wl_resource_get_user_data(r);
    struct wl_resource *tl = wl_resource_create(c, &xdg_toplevel_interface, wl_resource_get_version(r), id);
    if (!tl) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(tl, &xdg_toplevel_impl, s, xdg_toplevel_resource_destroy);
    if (!s) return;
    s->role = ROLE_TOPLEVEL;
    s->xdg_toplevel = tl;
    send_toplevel_configure(s);
}
/* ---- xdg_popup: menus, combo lists and tooltips are drawn as windows over their parent.
 * A positioner (anchor rectangle, anchor, gravity, offset, size) says where; the popup is
 * mapped as a toplevel-like window (so drawing, hit-testing and input need no special case) at
 * parent origin + parent window geometry + that position, flipped or slid to stay on the scene.
 * A popup with a grab is dismissed (popup_done) by a press outside its chain: popups_dismiss(). */
struct positioner {
    int w, h, ar_x, ar_y, ar_w, ar_h, off_x, off_y;
    uint32_t anchor, gravity, adjust;
};
static void scene_size(int *w, int *h);

/* Scene position of [par]'s window geometry origin (a popup's x/y already include everything above it). */
static void popup_origin(const struct surface *par, int *ox, int *oy) {
    *ox = par ? (par->placed ? par->x : 0) + par->wg_x : 0;
    *oy = par ? (par->placed ? par->y : 0) + par->wg_y : 0;
}

/* Scene position of the popup from its stored relative position (its own window geometry origin is removed). */
static void popup_sync(struct surface *s) {
    int ox, oy;
    popup_origin(s->popup_parent, &ox, &oy);
    s->x = ox + s->pop_rel_x - s->wg_x;
    s->y = oy + s->pop_rel_y - s->wg_y;
    s->placed = 1;
}

/* xdg-shell positioner geometry; stores the result as pop_rel_x/y. */
static void popup_place(struct surface *s, const struct positioner *p) {
    int ox, oy, sw = 0, sh = 0;
    popup_origin(s->popup_parent, &ox, &oy);
    int ax = p->ar_x, ay = p->ar_y;
    switch (p->anchor) {
        case 3: case 5: case 6: break;                 /* left */
        case 4: case 7: case 8: ax += p->ar_w; break;  /* right */
        default: ax += p->ar_w / 2;
    }
    switch (p->anchor) {
        case 1: case 5: case 7: break;                 /* top */
        case 2: case 6: case 8: ay += p->ar_h; break;  /* bottom */
        default: ay += p->ar_h / 2;
    }
    int x, y;
    switch (p->gravity) {
        case 3: case 5: case 6: x = ax - p->w; break;  /* grows left */
        case 4: case 7: case 8: x = ax; break;         /* grows right */
        default: x = ax - p->w / 2;
    }
    switch (p->gravity) {
        case 1: case 5: case 7: y = ay - p->h; break;  /* grows up */
        case 2: case 6: case 8: y = ay; break;         /* grows down */
        default: y = ay - p->h / 2;
    }
    x += p->off_x; y += p->off_y;
    scene_size(&sw, &sh);
    if (sw > 0 && sh > 0) {
        int right = p->gravity == 4 || p->gravity == 7 || p->gravity == 8;
        int left = p->gravity == 3 || p->gravity == 5 || p->gravity == 6;
        int down = p->gravity == 2 || p->gravity == 6 || p->gravity == 8;
        int up = p->gravity == 1 || p->gravity == 5 || p->gravity == 7;
        if (ox + x + p->w > sw && (p->adjust & 4) && right) {          /* flip_x */
            int nx = p->ar_x - p->w - p->off_x;
            if (ox + nx >= 0) x = nx;
        } else if (ox + x < 0 && (p->adjust & 4) && left) {
            int nx = p->ar_x + p->ar_w - p->off_x;
            if (ox + nx + p->w <= sw) x = nx;
        }
        if (oy + y + p->h > sh && (p->adjust & 8) && down) {           /* flip_y */
            int ny = p->ar_y - p->h - p->off_y;
            if (oy + ny >= 0) y = ny;
        } else if (oy + y < 0 && (p->adjust & 8) && up) {
            int ny = p->ar_y + p->ar_h - p->off_y;
            if (oy + ny + p->h <= sh) y = ny;
        }
        /* slide: whatever still sticks out is pushed back in (a popup larger than the scene keeps its top-left) */
        if (ox + x + p->w > sw) x = sw - p->w - ox;
        if (oy + y + p->h > sh) y = sh - p->h - oy;
        if (ox + x < 0) x = -ox;
        if (oy + y < 0) y = -oy;
    }
    s->pop_rel_x = x;
    s->pop_rel_y = y;
}

static void popup_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void popup_grab(struct wl_client *c, struct wl_resource *r, struct wl_resource *seat, uint32_t serial) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) s->popup_grab = 1;
}
static void popup_reposition(struct wl_client *c, struct wl_resource *r, struct wl_resource *positioner,
                             uint32_t token) {}  /* xdg_wm_base is advertised at version 1: no repositioning */
static const struct xdg_popup_interface popup_impl = {
    .destroy = popup_destroy,
    .grab = popup_grab,
    .reposition = popup_reposition,
};
static void popup_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->xdg_popup = NULL;
    s->popup_grab = 0;
    unmap_toplevel(s);
    s->placed = 0;
    s->role = ROLE_NONE;  /* an xdg_surface may be given a new role after its popup is destroyed */
    if (g_key_target == s) g_key_target = s->popup_parent;
    s->popup_parent = NULL;
    schedule_render();
}
static void xdg_surface_get_popup(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                  struct wl_resource *parent, struct wl_resource *positioner) {
    struct surface *s = wl_resource_get_user_data(r);
    struct surface *par = parent ? wl_resource_get_user_data(parent) : NULL;
    struct positioner *pos = positioner ? wl_resource_get_user_data(positioner) : NULL;
    struct wl_resource *p = wl_resource_create(c, &xdg_popup_interface, wl_resource_get_version(r), id);
    if (!p) { wl_client_post_no_memory(c); return; }
    if (!s || !par || !pos || s->role != ROLE_NONE || pos->w <= 0 || pos->h <= 0) {
        /* nothing to place it on (or already something else): refuse it, as before popups were drawn */
        wl_resource_set_implementation(p, &popup_impl, NULL, NULL);
        xdg_popup_send_popup_done(p);
        return;
    }
    s->role = ROLE_TOPLEVEL;
    s->xdg_popup = p;
    s->popup_parent = par;
    s->popup_grab = 0;
    wl_resource_set_implementation(p, &popup_impl, s, popup_resource_destroy);
    popup_place(s, pos);
    popup_sync(s);
    xdg_popup_send_configure(p, s->pop_rel_x, s->pop_rel_y, pos->w, pos->h);
    xdg_surface_send_configure(r, wl_display_next_serial(g_display));
}

/* Is [t] a popup of [root] (or of a popup of it), or [root] itself? */
static int popup_in_chain(const struct surface *t, const struct surface *root) {
    for (int depth = 0; t && depth < 16; depth++, t = t->popup_parent)
        if (t == root) return 1;
    return 0;
}

/* A press landed on [target] (NULL = nothing): dismiss every grabbing popup whose chain does not contain it.
 * Returns 1 if any popup was dismissed (the press is then swallowed, as menus do on every desktop). */
static int popups_dismiss(const struct surface *target) {
    struct surface *s, *tmp;
    int dismissed = 0;
    wl_list_for_each_safe(s, tmp, &g_toplevels, toplevel_link) {
        if (!s->xdg_popup || !s->popup_grab) continue;
        if (popup_in_chain(target, s)) continue;  /* a press on the popup, or on one opened from it, keeps it */
        xdg_popup_send_popup_done(s->xdg_popup);
        dismissed = 1;
    }
    if (dismissed) wl_display_flush_clients(g_display);
    return dismissed;
}
static void xdg_surface_set_geometry(struct wl_client *c, struct wl_resource *r,
                                     int32_t x, int32_t y, int32_t w, int32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->wg_x = x;
    s->wg_y = y;
    if (s->xdg_popup) { popup_sync(s); schedule_render(); }
}
static void xdg_surface_ack_configure(struct wl_client *c, struct wl_resource *r, uint32_t serial) {}
static const struct xdg_surface_interface xdg_surface_impl = {
    .destroy = xdg_surface_destroy_req,
    .get_toplevel = xdg_surface_get_toplevel,
    .get_popup = xdg_surface_get_popup,
    .set_window_geometry = xdg_surface_set_geometry,
    .ack_configure = xdg_surface_ack_configure,
};
static void xdg_surface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) s->xdg_surface = NULL;
}

static void xdg_wm_base_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

/* A positioner keeps what the client set (size, anchor rectangle, anchor, gravity, offset, constraint
 * adjustment); xdg_surface.get_popup reads it (popup_place). Every request must still land somewhere:
 * a resource without an implementation makes libwayland abort on the first request to it. */
static void positioner_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void positioner_set_size(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {
    struct positioner *p = wl_resource_get_user_data(r);
    if (p) { p->w = w; p->h = h; }
}
static void positioner_set_anchor_rect(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y,
                                       int32_t w, int32_t h) {
    struct positioner *p = wl_resource_get_user_data(r);
    if (p) { p->ar_x = x; p->ar_y = y; p->ar_w = w; p->ar_h = h; }
}
static void positioner_set_anchor(struct wl_client *c, struct wl_resource *r, uint32_t a) {
    struct positioner *p = wl_resource_get_user_data(r);
    if (p) p->anchor = a;
}
static void positioner_set_gravity(struct wl_client *c, struct wl_resource *r, uint32_t g) {
    struct positioner *p = wl_resource_get_user_data(r);
    if (p) p->gravity = g;
}
static void positioner_set_constraint_adjustment(struct wl_client *c, struct wl_resource *r, uint32_t a) {
    struct positioner *p = wl_resource_get_user_data(r);
    if (p) p->adjust = a;
}
static void positioner_set_offset(struct wl_client *c, struct wl_resource *r, int32_t x, int32_t y) {
    struct positioner *p = wl_resource_get_user_data(r);
    if (p) { p->off_x = x; p->off_y = y; }
}
static void positioner_set_reactive(struct wl_client *c, struct wl_resource *r) {}
static void positioner_set_parent_size(struct wl_client *c, struct wl_resource *r, int32_t w, int32_t h) {}
static void positioner_set_parent_configure(struct wl_client *c, struct wl_resource *r, uint32_t serial) {}
static const struct xdg_positioner_interface positioner_impl = {
    .destroy = positioner_destroy,
    .set_size = positioner_set_size,
    .set_anchor_rect = positioner_set_anchor_rect,
    .set_anchor = positioner_set_anchor,
    .set_gravity = positioner_set_gravity,
    .set_constraint_adjustment = positioner_set_constraint_adjustment,
    .set_offset = positioner_set_offset,
    .set_reactive = positioner_set_reactive,
    .set_parent_size = positioner_set_parent_size,
    .set_parent_configure = positioner_set_parent_configure,
};
static void positioner_resource_destroy(struct wl_resource *r) { free(wl_resource_get_user_data(r)); }

static void xdg_wm_base_create_positioner(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *p = wl_resource_create(c, &xdg_positioner_interface, wl_resource_get_version(r), id);
    if (!p) { wl_client_post_no_memory(c); return; }
    struct positioner *pos = calloc(1, sizeof(*pos));
    if (!pos) { wl_resource_destroy(p); wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(p, &positioner_impl, pos, positioner_resource_destroy);
}
static void xdg_wm_base_get_xdg_surface(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                        struct wl_resource *surf) {
    struct surface *s = wl_resource_get_user_data(surf);
    struct wl_resource *xs = wl_resource_create(c, &xdg_surface_interface, wl_resource_get_version(r), id);
    if (!xs) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(xs, &xdg_surface_impl, s, xdg_surface_resource_destroy);
    if (s) s->xdg_surface = xs;
}
static void xdg_wm_base_pong(struct wl_client *c, struct wl_resource *r, uint32_t serial) {}
static const struct xdg_wm_base_interface xdg_wm_base_impl = {
    .destroy = xdg_wm_base_destroy,
    .create_positioner = xdg_wm_base_create_positioner,
    .get_xdg_surface = xdg_wm_base_get_xdg_surface,
    .pong = xdg_wm_base_pong,
};
static void bind_xdg_wm_base(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &xdg_wm_base_interface, ver, id);
    wl_resource_set_implementation(r, &xdg_wm_base_impl, NULL, NULL);
}

/* ------------------------------------------------------------------ banner_desktop_v1 */

static void desktop_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void desktop_set_desktop(struct wl_client *c, struct wl_resource *r, struct wl_resource *surface) {
    struct surface *s = wl_resource_get_user_data(surface);
    if (!s || (s->role != ROLE_NONE && s->role != ROLE_DESKTOP)) return;
    s->role = ROLE_DESKTOP;
    g_desktop = s;
    droiddeck_log("desktop", "Windows virtual desktop created by %s", client_name(c));
    schedule_render();
}
static void desktop_set_window(struct wl_client *c, struct wl_resource *r, struct wl_resource *surface,
                               uint32_t hwnd, int32_t x, int32_t y) {
    struct surface *s = wl_resource_get_user_data(surface);
    if (!s) return;
    if (s->placed && (s->x != x || s->y != y) && s->mapped && log_budget()) {
        char name[160];
        describe(s, name, sizeof(name));
        droiddeck_log("window", "moved %s to %d,%d", name, x, y);
    }
    s->hwnd = hwnd;
    s->x = x;
    s->y = y;
    s->placed = 1;
    if (s->mapped) apply_zorder();
    schedule_render();
}
static void desktop_set_zorder(struct wl_client *c, struct wl_resource *r, struct wl_array *hwnds) {
    size_t count = hwnds->size / sizeof(uint32_t);
    uint32_t *copy = count ? malloc(count * sizeof(uint32_t)) : NULL;
    if (count && !copy) return;
    if (count) memcpy(copy, hwnds->data, count * sizeof(uint32_t));
    free(g_zorder);
    g_zorder = copy;
    g_zorder_count = count;
    apply_zorder();
    schedule_render();
}
static const struct banner_desktop_v1_interface desktop_impl = {
    .destroy = desktop_destroy_req,
    .set_desktop = desktop_set_desktop,
    .set_window = desktop_set_window,
    .set_zorder = desktop_set_zorder,
};
static void bind_desktop(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &banner_desktop_v1_interface, ver, id);
    wl_resource_set_implementation(r, &desktop_impl, NULL, NULL);
}

/* ------------------------------------------------------------------ wl_output */

/* wl_output v3+ has a request (release); without an implementation the first client to send it
 * aborted the compositor. */
static void output_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct wl_output_interface output_impl = { .release = output_release };

/* Every bound wl_output, so a resized output (a foldable opening) can send its new mode. */
static struct wl_list g_outputs;
static void output_resource_destroy(struct wl_resource *r) { wl_list_remove(wl_resource_get_link(r)); }

static void output_send_mode(struct wl_resource *r) {
    wl_output_send_mode(r, WL_OUTPUT_MODE_CURRENT | WL_OUTPUT_MODE_PREFERRED,
                        g_output_w > 0 ? g_output_w : 1920, g_output_h > 0 ? g_output_h : 1080,
                        g_output_refresh_mhz > 0 ? g_output_refresh_mhz : 60000);
}

static void bind_output(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_output_interface, ver, id);
    if (!r) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(r, &output_impl, NULL, output_resource_destroy);
    wl_list_insert(&g_outputs, wl_resource_get_link(r));
    wl_output_send_geometry(r, 0, 0, 340, 190, WL_OUTPUT_SUBPIXEL_UNKNOWN,
                            "DroidDeck", "Wayland", WL_OUTPUT_TRANSFORM_NORMAL);
    output_send_mode(r);
    if (ver >= WL_OUTPUT_NAME_SINCE_VERSION) {
        wl_output_send_name(r, "DroidDeck-1");
        wl_output_send_description(r, "DroidDeck display");
    }
    if (ver >= 2) {
        wl_output_send_scale(r, 1);
        wl_output_send_done(r);
    }
}

/* ------------------------------------------------------------------ rendering */

struct draw_list { struct vkp_draw *d; int n, cap; };

static struct vkp_image *surface_image(struct surface *s) {
    if (!s->has_content) return NULL;
    if (s->shm_img) return s->shm_img;
    return s->dmabuf_buf ? s->dmabuf_buf->img : NULL;
}

/* HDR (gate open) only: the scene's HDR surface whose current frame is one of the game's gralloc buffers
 * that the compositor's own driver could NOT import (a 10-bit UBWC layout it does not take, say). Such a
 * frame has no draw, so neither layer_candidate() nor ahb_layer_only_candidate() (toplevels only) can
 * find it - and a Vulkan game's swapchain is a SUBSURFACE of its window. Remembered here while the scene
 * is built so it can still go on the display layer, which never needed the import. Reset per scene;
 * never set while the HDR gate is closed. */
static struct surface *g_hdr_unimported;
static int g_hdr_unimported_rect[4], g_hdr_unimported_below; /* scene x,y,w,h; draws under it */

static void note_hdr_unimported(const struct draw_list *dl, struct surface *s, int ox, int oy) {
    if (!s->dmabuf_buf || s->dmabuf_buf->img || !ahb_swapchain_has_ahb(s->dmabuf_buf)) return;
    const struct droiddeck_color *c = droiddeck_color_of(s->resource);
    if (!c || !c->dataspace) return;
    if (s->src_set && (s->src[0] != 0 || s->src[1] != 0 || (int)(s->src[2] + 0.5f) != s->buf_w ||
                       (int)(s->src[3] + 0.5f) != s->buf_h)) return; /* cropped: the layer shows whole buffers */
    int dw, dh;
    surface_size(s, &dw, &dh);
    g_hdr_unimported = s;
    g_hdr_unimported_rect[0] = ox; g_hdr_unimported_rect[1] = oy;
    g_hdr_unimported_rect[2] = dw; g_hdr_unimported_rect[3] = dh;
    g_hdr_unimported_below = dl->n;
}

/* A client that describes opaque regions can intentionally leave part of an alpha buffer see-through.
 * Gamescope uses this for its full-size Steam notification and overlay planes. */
static int surface_translucent(const struct surface *s, int w, int h) {
    if (!s->buf_alpha) return 0;
    const struct client_info *ci = client_info_of(wl_resource_get_client(s->resource));
    if (!ci || !ci->declares_opaque) return 0;
    const int *o = s->opaque;
    return !(o[2] > 0 && o[0] <= 0 && o[1] <= 0 &&
             (long long)o[0] + o[2] >= w && (long long)o[1] + o[3] >= h);
}

static void add_surface(struct draw_list *dl, struct surface *s, int ox, int oy) {
    struct vkp_image *img = surface_image(s);
    float sx = 0, sy = 0, sw = (float)s->buf_w, sh = (float)s->buf_h;
    int dw, dh;

    if (!img) {
        if (g_zero_copy && droiddeck_color_hdr_open()) note_hdr_unimported(dl, s, ox, oy);
        return;
    }
    if (s->src_set) { sx = s->src[0]; sy = s->src[1]; sw = s->src[2]; sh = s->src[3]; }
    surface_size(s, &dw, &dh);
    if (dw <= 0 || dh <= 0 || sw <= 0 || sh <= 0) return;
    if (dl->n == dl->cap) {
        int cap = dl->cap ? dl->cap * 2 : 32;
        struct vkp_draw *d = realloc(dl->d, (size_t)cap * sizeof(*d));
        if (!d) return;
        dl->d = d;
        dl->cap = cap;
    }
    dl->d[dl->n++] = (struct vkp_draw){img, sx, sy, sw, sh, ox, oy, dw, dh,
                                      surface_translucent(s, dw, dh)};
    s->drawn = 1;
}

static void add_tree(struct draw_list *dl, struct surface *s, int ox, int oy, int depth) {
    struct surface *c;
    if (depth > 8) return;
    wl_list_for_each(c, &s->children, child_link)
        if (c->below_parent) add_tree(dl, c, ox + c->sub_x, oy + c->sub_y, depth + 1);
    add_surface(dl, s, ox, oy);
    wl_list_for_each(c, &s->children, child_link)
        if (!c->below_parent) add_tree(dl, c, ox + c->sub_x, oy + c->sub_y, depth + 1);
}

/* Wine's shell (explorer.exe) is connected: this is a Winlator session, where Wine's screen is the
 * output (wl_output / xdg_output say so) and the windows are Wine windows. */
static int wine_shell_connected(void) {
    for (struct client_info *ci = g_clients; ci; ci = ci->next)
        if (!strcmp(ci->name, "explorer.exe")) return 1;
    return 0;
}

/* Wine's taskbar (the "start" bar). winewayland has no desktop protocol here (g_desktop is NULL), so the
 * compositor never learns where Wine put it (bottom of the screen) and used to center it like any other
 * window, i.e. under the first program window, which made the taskbar and the start button vanish.
 * It is explorer.exe's own toplevel, about as wide as the screen and a few dozen pixels tall. */
static int surface_is_taskbar(const struct surface *s) {
    int w, h, ow;
    if (g_desktop || !s->mapped || s->xdg_popup || s->fullscreen || s->tl_parent) return 0;
    if (strcmp(client_name(wl_resource_get_client(s->resource)), "explorer.exe")) return 0;
    surface_size(s, &w, &h);
    ow = g_output_w > 0 ? g_output_w : g_scene_w;
    return h > 0 && h <= 80 && ow > 0 && (long long)w * 10 >= (long long)ow * 9;
}

/* Height of the taskbar when there is one (the strip programs should not be centered under). */
static int taskbar_height(void) {
    struct surface *s;
    wl_list_for_each(s, &g_toplevels, toplevel_link) {
        if (surface_is_taskbar(s)) {
            int w, h;
            surface_size(s, &w, &h);
            return h;
        }
    }
    return 0;
}

static void scene_size(int *w, int *h);

/* Keep the taskbar above every window and dialog (Wine's taskbar is topmost), but below the menus (the
 * start menu is a popup of it) and below a window that fills the whole screen (a game): clicking a window
 * used to raise it over the taskbar. Cheap, and called after every change of the stacking order. */
static void stack_taskbar(void) {
    struct surface *s, *t = NULL, *top = NULL;
    struct wl_list *pos;
    int W, H, w, h;
    if (g_desktop) return;
    wl_list_for_each(s, &g_toplevels, toplevel_link)
        if (surface_is_taskbar(s)) { t = s; break; }
    if (!t) return;
    wl_list_for_each_reverse(s, &g_toplevels, toplevel_link)
        if (s != t && s->mapped && !s->xdg_popup) { top = s; break; }
    if (top) {
        scene_size(&W, &H);
        surface_size(top, &w, &h);
        if (top->fullscreen || (w >= W && h >= H)) return; /* a game on the whole screen covers it */
    }
    pos = g_toplevels.prev;
    while (pos != &g_toplevels) {
        struct surface *p = wl_container_of(pos, p, toplevel_link);
        if (!p->xdg_popup) break;
        pos = pos->prev;
    }
    if (pos == &t->toplevel_link) return;
    wl_list_remove(&t->toplevel_link);
    wl_list_insert(pos, &t->toplevel_link);
}

/* Scene size: the desktop's. Without one: in a Wine session the output's (Wine's screen), so the picture
 * stays at 1:1 whichever program window opens or closes; otherwise the largest window's (a single
 * fullscreen game then fills the screen exactly as before). */
static void scene_size(int *w, int *h) {
    struct surface *s;
    long long best = 0;

    if (g_desktop && g_desktop->has_content) {
        surface_size(g_desktop, w, h);
        g_desktop_w = *w;
        g_desktop_h = *h;
        return;
    }
    if (g_desktop && g_desktop_w > 0) { *w = g_desktop_w; *h = g_desktop_h; return; }
    *w = *h = 0;
    wl_list_for_each(s, &g_toplevels, toplevel_link) {
        int sw, sh;
        surface_size(s, &sw, &sh);
        if ((long long)sw * sh > best) { best = (long long)sw * sh; *w = sw; *h = sh; }
    }
    if (g_output_w > 0 && g_output_h > 0 && wine_shell_connected()) {
        /* Wine laid its screen out at the output's size: showing the largest window instead scaled the whole
         * screen to it (a 1024x576 file manager came out 1.25x too big, the taskbar was pushed off the
         * picture) and rescaled it every time a bigger or smaller window came and went, which flickered.
         * Only a fullscreen window larger than Wine's mode may grow the scene. An ordinary Wine window taller
         * or wider than the screen (a launcher dialog 723x644 at 119,-50 on a 960x544 screen, a game window
         * with its frame 968x556) is clipped like on Windows: growing the scene for it shrank the whole picture
         * and lifted the taskbar off the bottom of the screen. */
        *w = g_output_w;
        *h = g_output_h;
        wl_list_for_each(s, &g_toplevels, toplevel_link) {
            int sw, sh;
            if (!s->mapped || !s->fullscreen || s->xdg_popup) continue;
            surface_size(s, &sw, &sh);
            if (sw > *w) *w = sw;
            if (sh > *h) *h = sh;
        }
        return;
    }
    if (*w <= 0 || *h <= 0) {
        /* No window for a moment (a program unmaps one window and maps the next, e.g. a file dialog
         * replacing its parent): keep the last scene size instead of jumping to the default and back,
         * which re-fitted the whole screen and showed up as a flash. */
        if (g_scene_w > 0 && g_scene_h > 0) { *w = g_scene_w; *h = g_scene_h; }
        else { *w = INPUT_SPACE_W; *h = INPUT_SPACE_H; }
    }
}

/* Without a Wine desktop nothing positions the windows: every toplevel used to sit at 0,0, so a window
 * opened over another (Azahar's Configure dialog over its main window) hid it completely. Now each is
 * centered on the scene, and a dialog on the window it belongs to (set_parent), kept inside the scene.
 * Windows the user dragged (auto_pos cleared), Wine windows (hwnd) and popups (placed from their
 * positioner by popup_sync) are left alone; popups are re-synced because their parent may have moved. */
static void layout_toplevels(void) {
    struct surface *s;
    int W, H;
    if (g_desktop) return;
    scene_size(&W, &H);
    const int tb_h = taskbar_height(); /* programs are centered above the taskbar, like Wine's work area */
    for (int pass = 0; pass < 2; pass++) { /* a dialog listed before its parent is settled on the second pass */
        wl_list_for_each(s, &g_toplevels, toplevel_link) {
            int w, h, x, y, WH = H - tb_h;
            if (s->xdg_popup || s->hwnd || s->fullscreen) continue;
            if (s->placed && !s->auto_pos) continue;
            surface_size(s, &w, &h);
            if (WH < h) WH = H; /* taller than the work area: the whole screen, as before */
            x = (W - w) / 2;
            y = (WH - h) / 2;
            if (surface_is_taskbar(s)) {
                x = (W - w) / 2;
                y = H - h; /* docked at the bottom, where Wine drew it */
                WH = H;
            } else if (s->tl_parent && s->tl_parent != s && s->tl_parent->mapped) {
                const struct surface *p = s->tl_parent;
                int pw, ph;
                surface_size(p, &pw, &ph);
                x = (p->placed ? p->x : 0) + (pw - w) / 2;
                y = (p->placed ? p->y : 0) + (ph - h) / 2;
            }
            if (x + w > W) x = W - w;
            if (y + h > WH) y = WH - h;
            if (x < 0) x = 0;
            if (y < 0) y = 0;
            s->x = x;
            s->y = y;
            s->placed = 1;
            s->auto_pos = 1;
        }
    }
    wl_list_for_each(s, &g_toplevels, toplevel_link)
        if (s->xdg_popup) popup_sync(s);
}

/* ------------------------------------------------------------------ wlr-layer-shell
 *
 * zwlr_layer_shell_v1 lets a Wayland client (a panel, a notification daemon, a launcher, a lock screen)
 * put a surface on one of four layers of the output: background and bottom go below every toplevel,
 * top and overlay above. Position comes from the anchor and margins, relative to the scene (the same
 * area the toplevels are drawn in, see scene_size). Not done: the exclusive zone does not shrink
 * toplevels, and the input region is ignored (a layer surface takes input over its whole rectangle,
 * like toplevel_at does for windows).
 */

static void layer_size(const struct layer_state *st, int W, int H, uint32_t *w, uint32_t *h) {
    int left = !!(st->anchor & ZWLR_LAYER_SURFACE_V1_ANCHOR_LEFT);
    int right = !!(st->anchor & ZWLR_LAYER_SURFACE_V1_ANCHOR_RIGHT);
    int top = !!(st->anchor & ZWLR_LAYER_SURFACE_V1_ANCHOR_TOP);
    int bottom = !!(st->anchor & ZWLR_LAYER_SURFACE_V1_ANCHOR_BOTTOM);
    long cw = st->width, ch = st->height;
    /* An axis asked for as 0: the scene minus the margins when anchored to both of its edges, else
     * the whole axis (the spec leaves it to the compositor). */
    if (cw == 0) cw = (left && right) ? (long)W - st->margin[3] - st->margin[1] : W;
    if (ch == 0) ch = (top && bottom) ? (long)H - st->margin[0] - st->margin[2] : H;
    if (cw < 1) cw = 1;
    if (ch < 1) ch = 1;
    *w = (uint32_t)cw;
    *h = (uint32_t)ch;
}

static void layer_send_configure(struct surface *s) {
    int W, H;
    uint32_t w, h;
    if (!s->layer_res) return;
    scene_size(&W, &H);
    layer_size(&s->layer_cur, W, H, &w, &h);
    zwlr_layer_surface_v1_send_configure(s->layer_res, wl_display_next_serial(g_display), w, h);
}

/* Scene position from the anchor and margins; kept in x, y, placed (see struct surface). */
static void layer_place(struct surface *s) {
    int W, H, w, h, x, y;
    const uint32_t a = s->layer_cur.anchor;
    const int32_t *m = s->layer_cur.margin;
    scene_size(&W, &H);
    surface_size(s, &w, &h);
    if ((a & ZWLR_LAYER_SURFACE_V1_ANCHOR_LEFT) && (a & ZWLR_LAYER_SURFACE_V1_ANCHOR_RIGHT)) x = m[3];
    else if (a & ZWLR_LAYER_SURFACE_V1_ANCHOR_RIGHT) x = W - w - m[1];
    else if (a & ZWLR_LAYER_SURFACE_V1_ANCHOR_LEFT) x = m[3];
    else x = (W - w) / 2;
    if ((a & ZWLR_LAYER_SURFACE_V1_ANCHOR_TOP) && (a & ZWLR_LAYER_SURFACE_V1_ANCHOR_BOTTOM)) y = m[0];
    else if (a & ZWLR_LAYER_SURFACE_V1_ANCHOR_BOTTOM) y = H - h - m[2];
    else if (a & ZWLR_LAYER_SURFACE_V1_ANCHOR_TOP) y = m[0];
    else y = (H - h) / 2;
    s->x = x;
    s->y = y;
    s->placed = 1;
}

static void layer_map(struct surface *s) {
    if (s->layer_mapped) return;
    s->layer_mapped = 1;
    wl_list_insert(g_layers[s->layer_cur.level].prev, &s->layer_link); /* new surfaces start on top of their layer */
    droiddeck_log("layer", "opened layer surface \"%s\" (%s) on layer %u", s->layer_ns ? s->layer_ns : "",
                  client_name(wl_resource_get_client(s->resource)), s->layer_cur.level);
}

static void layer_unmap(struct surface *s) {
    if (!s->layer_mapped) return;
    s->layer_mapped = 0;
    wl_list_remove(&s->layer_link);
    wl_list_init(&s->layer_link);
    s->placed = 0;
    if (g_grab == s) g_grab = NULL;
    if (g_key_target == s) g_key_target = NULL;
    if (g_ime_click == s) g_ime_click = NULL;
    droiddeck_log("layer", "closed layer surface \"%s\"", s->layer_ns ? s->layer_ns : "");
    schedule_render();
}

/* Called from surface_commit for a surface with the layer role. The first commit (no buffer yet) is
 * answered with a configure; the surface maps once it has content. A commit that changes the state
 * is answered with a new configure; one that removes the buffer unmaps it and starts over. */
static void layer_surface_commit(struct surface *s) {
    if (!s->layer_res) return;
    if (!s->layer_configured || memcmp(&s->layer_pend, &s->layer_cur, sizeof(s->layer_cur)) != 0) {
        int relink = s->layer_mapped && s->layer_pend.level != s->layer_cur.level;
        if (relink) { wl_list_remove(&s->layer_link); }
        s->layer_cur = s->layer_pend;
        if (relink) wl_list_insert(g_layers[s->layer_cur.level].prev, &s->layer_link);
        s->layer_configured = 1;
        layer_send_configure(s);
    }
    if (s->has_content) {
        layer_map(s);
        layer_place(s);
    } else if (s->layer_mapped) {
        layer_unmap(s);
        s->layer_configured = 0;
    }
}

/* The wl_surface is going away: drop the layer surface's links and let its resource outlive us inert. */
static void layer_surface_gone(struct surface *s) {
    layer_unmap(s);
    if (s->layer_res) wl_resource_set_user_data(s->layer_res, NULL);
    s->layer_res = NULL;
    free(s->layer_ns);
    s->layer_ns = NULL;
}

static void layer_surface_resource_destroy(struct wl_resource *r) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    layer_unmap(s);
    s->layer_res = NULL;
    s->layer_configured = 0;
    free(s->layer_ns);
    s->layer_ns = NULL;
    schedule_render();
}

static void layer_surface_set_size(struct wl_client *c, struct wl_resource *r, uint32_t w, uint32_t h) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->layer_pend.width = w;
    s->layer_pend.height = h;
}
static void layer_surface_set_anchor(struct wl_client *c, struct wl_resource *r, uint32_t anchor) {
    struct surface *s = wl_resource_get_user_data(r);
    if (anchor & ~15u) {
        wl_resource_post_error(r, ZWLR_LAYER_SURFACE_V1_ERROR_INVALID_ANCHOR, "invalid anchor %u", anchor);
        return;
    }
    if (s) s->layer_pend.anchor = anchor;
}
static void layer_surface_set_exclusive_zone(struct wl_client *c, struct wl_resource *r, int32_t zone) {
    struct surface *s = wl_resource_get_user_data(r);
    if (s) s->layer_pend.zone = zone;
}
static void layer_surface_set_margin(struct wl_client *c, struct wl_resource *r,
                                     int32_t top, int32_t right, int32_t bottom, int32_t left) {
    struct surface *s = wl_resource_get_user_data(r);
    if (!s) return;
    s->layer_pend.margin[0] = top;
    s->layer_pend.margin[1] = right;
    s->layer_pend.margin[2] = bottom;
    s->layer_pend.margin[3] = left;
}
static void layer_surface_set_keyboard_interactivity(struct wl_client *c, struct wl_resource *r, uint32_t k) {
    struct surface *s = wl_resource_get_user_data(r);
    if (k > ZWLR_LAYER_SURFACE_V1_KEYBOARD_INTERACTIVITY_ON_DEMAND) {
        wl_resource_post_error(r, ZWLR_LAYER_SURFACE_V1_ERROR_INVALID_KEYBOARD_INTERACTIVITY,
                               "invalid keyboard interactivity %u", k);
        return;
    }
    if (s) s->layer_pend.kbd = k;
}
/* The popup was already dismissed by xdg_surface.get_popup (popups are not drawn here). */
static void layer_surface_get_popup(struct wl_client *c, struct wl_resource *r, struct wl_resource *popup) {}
static void layer_surface_ack_configure(struct wl_client *c, struct wl_resource *r, uint32_t serial) {}
static void layer_surface_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void layer_surface_set_layer(struct wl_client *c, struct wl_resource *r, uint32_t layer) {
    struct surface *s = wl_resource_get_user_data(r);
    if (layer > ZWLR_LAYER_SHELL_V1_LAYER_OVERLAY) {
        wl_resource_post_error(r, ZWLR_LAYER_SHELL_V1_ERROR_INVALID_LAYER, "invalid layer %u", layer);
        return;
    }
    if (s) s->layer_pend.level = layer;
}
static void layer_surface_set_exclusive_edge(struct wl_client *c, struct wl_resource *r, uint32_t edge) {}

static const struct zwlr_layer_surface_v1_interface layer_surface_impl = {
    .set_size = layer_surface_set_size,
    .set_anchor = layer_surface_set_anchor,
    .set_exclusive_zone = layer_surface_set_exclusive_zone,
    .set_margin = layer_surface_set_margin,
    .set_keyboard_interactivity = layer_surface_set_keyboard_interactivity,
    .get_popup = layer_surface_get_popup,
    .ack_configure = layer_surface_ack_configure,
    .destroy = layer_surface_destroy_req,
    .set_layer = layer_surface_set_layer,
    .set_exclusive_edge = layer_surface_set_exclusive_edge,
};

static void layer_shell_get_layer_surface(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                          struct wl_resource *surface, struct wl_resource *output,
                                          uint32_t layer, const char *ns) {
    struct surface *s = wl_resource_get_user_data(surface);
    if (layer > ZWLR_LAYER_SHELL_V1_LAYER_OVERLAY) {
        wl_resource_post_error(r, ZWLR_LAYER_SHELL_V1_ERROR_INVALID_LAYER, "invalid layer %u", layer);
        return;
    }
    struct wl_resource *ls = wl_resource_create(c, &zwlr_layer_surface_v1_interface, wl_resource_get_version(r), id);
    if (!ls) { wl_client_post_no_memory(c); return; }
    /* A resource without an implementation makes libwayland abort on its first request, so every
     * path below gives it one, even when the request is refused. */
    if (!s || (s->role != ROLE_NONE && s->role != ROLE_LAYER) || s->layer_res) {
        wl_resource_set_implementation(ls, &layer_surface_impl, NULL, NULL);
        wl_resource_post_error(r, ZWLR_LAYER_SHELL_V1_ERROR_ROLE, "wl_surface already has a role");
        return;
    }
    if (s->has_content || s->idle_buffer) {
        wl_resource_set_implementation(ls, &layer_surface_impl, NULL, NULL);
        wl_resource_post_error(r, ZWLR_LAYER_SHELL_V1_ERROR_ALREADY_CONSTRUCTED,
                               "wl_surface already has a buffer attached or committed");
        return;
    }
    wl_resource_set_implementation(ls, &layer_surface_impl, s, layer_surface_resource_destroy);
    s->role = ROLE_LAYER;
    s->layer_res = ls;
    memset(&s->layer_pend, 0, sizeof(s->layer_pend));
    s->layer_pend.level = layer;
    s->layer_cur = s->layer_pend;
    s->layer_configured = 0;
    free(s->layer_ns);
    s->layer_ns = ns ? strdup(ns) : NULL;
}
static void layer_shell_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct zwlr_layer_shell_v1_interface layer_shell_impl = {
    .get_layer_surface = layer_shell_get_layer_surface,
    .destroy = layer_shell_destroy,
};
static void bind_layer_shell(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &zwlr_layer_shell_v1_interface, ver, id);
    if (!r) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(r, &layer_shell_impl, NULL, NULL);
}

/* Draw the layers lo..hi (inclusive) in order; each surface is placed again so a change of scene
 * size is followed without waiting for the client's next commit. */
static void layers_add(struct draw_list *dl, int lo, int hi) {
    for (int l = lo; l <= hi; l++) {
        struct surface *s;
        wl_list_for_each(s, &g_layers[l], layer_link) {
            layer_place(s);
            add_tree(dl, s, s->x, s->y, 0);
        }
    }
}

/* Topmost mapped layer surface under the point among the layers hi down to lo. */
static struct surface *layer_at(double x, double y, int hi, int lo) {
    for (int l = hi; l >= lo; l--) {
        struct surface *s;
        wl_list_for_each_reverse(s, &g_layers[l], layer_link) {
            int w, h;
            surface_size(s, &w, &h);
            if (x >= s->x && y >= s->y && x < s->x + w && y < s->y + h) return s;
        }
    }
    return NULL;
}

/* A layer surface on top or overlay that asked for exclusive keyboard focus (a lock screen, a
 * launcher): while one is mapped every key goes to it. */
static struct surface *layer_exclusive_focus(void) {
    for (int l = ZWLR_LAYER_SHELL_V1_LAYER_OVERLAY; l >= ZWLR_LAYER_SHELL_V1_LAYER_TOP; l--) {
        struct surface *s;
        wl_list_for_each_reverse(s, &g_layers[l], layer_link)
            if (s->layer_cur.kbd == ZWLR_LAYER_SURFACE_V1_KEYBOARD_INTERACTIVITY_EXCLUSIVE) return s;
    }
    return NULL;
}

static void fire_all_frames(void) {
    struct surface *s;
    wl_list_for_each(s, &g_surfaces, link) fire_frames(&s->frames);
}

/* With no output window (the app is in the background, or the SurfaceView is being rebuilt)
 * nothing gets drawn, but the clients must not be left waiting on us. A FIFO swapchain blocks
 * in its present until its wp_presentation feedback and frame callback arrive, and a client
 * blocked there stops pumping messages: winhandler.exe then wedges behind it and the app
 * concludes the program has exited and closes the whole session. (DXVK's mailbox presents
 * never wait, which is why only OpenGL/Zink clients died on a background/resume.) Answer every
 * pending frame and feedback as discarded, and keep doing so until a window is back. */
static void pace_without_output(void) {
    struct surface *s;
    wl_list_for_each(s, &g_surfaces, link) {
        fire_frames(&s->frames);
        feedback_discard_all(&s->feedback);
    }
    wl_display_flush_clients(g_display);
}

static int on_frame_timer(void *data) {
    pace_without_output();
    if (vkp_has_window()) schedule_render(); /* it is back: draw the current scene */
    else if (g_frame_timer) wl_event_source_timer_update(g_frame_timer, 16);
    return 0;
}

/* Layer mode: the index of a draw that shows a whole client GPU frame over the whole scene (one
 * fullscreen game), or -1. Only the top two positions are looked at: the game must be the topmost
 * draw, or have exactly ONE draw above it, which then goes on the overlay layer (sc_layer.h).
 * Anything deeper would need more display layers than HWC will compose. */
static int layer_candidate(const struct draw_list *dl, int scene_w, int scene_h) {
    for (int i = dl->n - 1; i >= 0 && i >= dl->n - 2; i--) {
        const struct vkp_draw *d = &dl->d[i];
        if (d->blend) continue; /* the translucent plane must not replace the opaque game layer */
        if (!vkp_image_is_dmabuf(d->img)) continue;
        if (d->dx != 0 || d->dy != 0 || d->dw != scene_w || d->dh != scene_h) continue;
        if (d->sx != 0 || d->sy != 0 || (int)d->sw != vkp_image_width(d->img) ||
            (int)d->sh != vkp_image_height(d->img)) continue;
        return i;
    }
    return -1;
}

/* Zero-copy: the surface whose current GPU frame `img` is (layer_candidate found the draw). */
static struct surface *surface_for_image(const struct vkp_image *img) {
    struct surface *s;
    wl_list_for_each(s, &g_surfaces, link)
        if (s->dmabuf_buf && s->dmabuf_buf->img == img) return s;
    return NULL;
}

/* Zero-copy: the topmost window whose frame is one of the game's AHardwareBuffers that this
 * renderer could NOT import (so it has no draw), covering the whole scene at 0,0 with nothing of
 * its own above it: it can only be shown on the layer. NULL otherwise. */
static struct surface *ahb_layer_only_candidate(int scene_w, int scene_h) {
    struct surface *s;
    int w, h;
    if (wl_list_empty(&g_toplevels)) return NULL;
    s = wl_container_of(g_toplevels.prev, s, toplevel_link);
    if (!s->dmabuf_buf || s->dmabuf_buf->img || !ahb_swapchain_has_ahb(s->dmabuf_buf)) return NULL;
    if ((g_desktop && !s->placed) || s->x != 0 || s->y != 0 || s->src_set || s->dst_set) return NULL;
    if (!wl_list_empty(&s->children)) return NULL;
    if (g_hide_shell && !strcmp(client_name(wl_resource_get_client(s->resource)), "explorer.exe")) return NULL;
    surface_size(s, &w, &h);
    if (w != scene_w || h != scene_h || s->buf_w != scene_w || s->buf_h != scene_h) return NULL;
    return s;
}

/* ---- HDR (droiddeck_color.h) in the scene
 * An HDR frame is only right on the game's own display layer: everything the compositor draws itself -
 * the scene blit, the effects chain, frame generation, its swapchain - is 8-bit sRGB, and a PQ-encoded
 * frame pushed through it as it stands comes out washed out. So a scene with HDR in it takes one of
 * three routes (hdr_plan):
 *   0  the HDR game ALONE on its display layer (zero-copy, or one copy) - with at most one SDR window
 *      above it on the overlay layer where this display can compose that. Best: nothing is converted.
 *   1  the HDR PICTURE: everything else without frame generation - screen effects on, a window above
 *      the game on a display that cannot take a second layer, a windowed game, zero-copy off. The whole
 *      scene is composed into ONE 10-bit PQ BT.2020 picture (SDR content placed at the SDR white; the
 *      effects run on it in 10-bit) and put on the game layer tagged BT2020_PQ (hdr_compose.h).
 *   2  frame generation: its extra frames need presents of their own, so the scene is composed into PQ
 *      and presented through an HDR10 swapchain - or, where the screen surface offers none,
 *      tone-mapped to SDR (correct colours instead of washed out).
 *   3  a frame the compositor could not import: only its display layer can show it, so effects and
 *      frame generation are skipped for it (said in the log).
 * The drawer's HDR output switch (droiddeck_color_output) OFF: the same routes, tone-mapped - route 0
 * becomes route 1 (the whole scene composed, tone-mapped to sRGB, onto the game layer UNtagged), route 2
 * tone-maps into an SDR swapchain, route 3 cannot (nothing can read those frames) and stays HDR, said
 * in the log. The game is told nothing; it keeps rendering HDR.
 * Nothing here runs while the HDR gate is closed. */

struct hdr_scene {
    struct vkp_hdr_frame hf;
    unsigned char *is_hdr;              /* per draw (calloc'd; free after the frame) */
    int n_hdr;
    const struct droiddeck_color *color;   /* the topmost HDR draw's description: what the picture is tagged */
    struct surface *who;                /* its surface, for the log */
    const char *why;                    /* route 1: why the game cannot be alone on its layer */
};

/* The HDR surface note_hdr_unimported() saw in THIS scene, when it covers the whole scene at 0,0 and
 * nothing is drawn above it: the display layer is the only place its frame can be shown. */
static struct surface *hdr_unimported_fullscreen(const struct draw_list *dl, int w, int h) {
    if (!g_hdr_unimported || g_hdr_unimported_below != dl->n) return NULL;
    if (g_hdr_unimported_rect[0] != 0 || g_hdr_unimported_rect[1] != 0 ||
        g_hdr_unimported_rect[2] != w || g_hdr_unimported_rect[3] != h) return NULL;
    return g_hdr_unimported;
}

static int is_hdr_surface(struct surface *s) {
    const struct droiddeck_color *c = s ? droiddeck_color_of(s->resource) : NULL;
    return c && c->dataspace;
}

/* Which route this scene takes (see above); fills hs. 0 whenever the gate is closed or no HDR is drawn. */
static int hdr_plan(const struct draw_list *dl, int w, int h, int fx_on, int framegen, struct hdr_scene *hs) {
    memset(hs, 0, sizeof(*hs));
    if (!droiddeck_color_hdr_open()) return 0;
    /* A fullscreen HDR frame this compositor could not import has no draw: layer only (route 3). */
    struct surface *un = hdr_unimported_fullscreen(dl, w, h);
    if (!un) {
        struct surface *lo = ahb_layer_only_candidate(w, h);
        if (lo && is_hdr_surface(lo)) un = lo;
    }
    if (un && g_zero_copy) { hs->color = droiddeck_color_of(un->resource); hs->who = un; return 3; }
    hs->hf.tonemap = !droiddeck_color_output();
    if (dl->n <= 0 || !(hs->is_hdr = calloc((size_t)dl->n, 1))) return 0;
    for (int i = 0; i < dl->n; i++) {
        struct surface *s = surface_for_image(dl->d[i].img);
        if (!is_hdr_surface(s)) continue;
        hs->is_hdr[i] = 1;
        hs->n_hdr++;
        hs->color = droiddeck_color_of(s->resource); /* later draws are above: the topmost wins */
        hs->who = s;
    }
    if (!hs->n_hdr) { free(hs->is_hdr); hs->is_hdr = NULL; return 0; }
    hs->hf.is_hdr = hs->is_hdr;
    hs->hf.color = hs->color;
    hs->hf.peak_nits = hs->color->max_cll > 0.0f ? hs->color->max_cll
                     : hs->color->has_st2086 ? hs->color->max_lum : 1000.0f;
    if (framegen) return 2;
    /* Route 0 when the game can be alone on its layer: no effects, zero-copy on, the fullscreen draw
     * is the HDR game, and above it nothing - or one window the overlay layer can carry. Not while the
     * HDR output switch is off: its frame as it stands is PQ, and only the composition can tone-map it. */
    int li = g_zero_copy ? layer_candidate(dl, w, h) : -1;
    int over = li >= 0 ? dl->n - 1 - li : 0;
    if (!hs->hf.tonemap && !fx_on && li >= 0 && hs->is_hdr[li] &&
        (over == 0 || (over == 1 && sc_layer_overlay_affordable())))
        return 0;
    hs->why = hs->hf.tonemap ? "HDR output is switched off in the drawer"
            : fx_on ? "screen effects are on"
            : !g_zero_copy ? "zero-copy presentation is off"
            : (li >= 0 && hs->is_hdr[li]) ? "a window is above the game and this display cannot compose a second layer"
            : "the HDR game is not one fullscreen window";
    return 1;
}

/* One line per change of route (and of its reason, and of the HDR output switch). */
static void hdr_note_route(int route, const struct hdr_scene *hs) {
    static int said = -1, said_tm = -1;
    static const char *said_why;
    const int tm = route != 0 && !droiddeck_color_output(); /* route 0 never runs with the switch off */
    if (route == said && tm == said_tm && (route != 1 || hs->why == said_why)) return;
    int was = said;
    said = route; said_why = hs->why; said_tm = tm;
    char name[160] = "the HDR game";
    if (hs->who) describe(hs->who, name, sizeof(name));
    switch (route) {
    case 1:
        if (tm)
            droiddeck_log("color", "tone-mapped picture for %s: %s - the whole scene is composed and tone-mapped to SDR "
                       "(HDR peak %.0f nits rolled off to SDR white, screen effects applied after it) on the game's "
                       "display layer, untagged", name, hs->why ? hs->why : "?", hs->hf.peak_nits);
        else
            droiddeck_log("color", "HDR picture for %s: %s - the whole scene is composed into one 10-bit PQ BT.2020 picture "
                       "(SDR content at %.0f nits, screen effects applied in 10-bit) on the game's display layer, tagged "
                       "BT2020_PQ", name, hs->why ? hs->why : "?", droiddeck_color_sdr_white());
        break;
    case 2:
        if (tm)
            droiddeck_log("color", "HDR with frame generation for %s, HDR output switched off: the scene is tone-mapped to "
                       "SDR and presented through an SDR screen swapchain", name);
        else
            droiddeck_log("color", "HDR with frame generation for %s: the scene is composed into PQ and presented through "
                       "the screen swapchain (HDR10 where the surface offers it, else tone-mapped to SDR)", name);
        break;
    case 3:
        if (tm)
            droiddeck_log("color", "HDR output is switched off, but %s's HDR frames cannot be imported by the compositor, "
                       "so nothing can tone-map them: they stay HDR on its own display layer", name);
        break; /* otherwise hdr_note_precedence says it */
    default:
        if (was == 1 || was == 2)
            droiddeck_log("color", "%s is back on its own display layer (no composition needed)", name);
        break;
    }
}

/* Say when effects / frame generation start or stop being skipped for an HDR game (once per change). */
static void hdr_note_precedence(struct surface *hs, int fx_on, int framegen) {
    static int fx_said = -1, fg_said = -1;
    int fx_skip = hs && fx_on, fg_skip = hs && framegen;
    char name[160] = "the game";
    if (hs) describe(hs, name, sizeof(name));
    if (fx_skip != fx_said) {
        if (fx_skip)
            droiddeck_log("color", "screen effects are NOT applied to %s: its HDR frames cannot be imported by the "
                       "compositor, so only its own display layer can show them (as they are)", name);
        else if (fx_said == 1)
            droiddeck_log("color", "screen effects apply to the scene again (no HDR game on its layer, or effects off)");
        fx_said = fx_skip;
    }
    if (fg_skip != fg_said) {
        if (fg_skip)
            droiddeck_log("color", "frame generation is NOT applied to %s: its HDR frames cannot be imported by the "
                       "compositor, so only its own display layer can show them (as they are)", name);
        else if (fg_said == 1)
            droiddeck_log("color", "frame generation applies again (no HDR game on its layer, or frame generation off)");
        fg_said = fg_skip;
    }
}

/* This scene went through the copy path: count every HDR-described surface in it, with the reason. */
static void hdr_count_copied(const struct draw_list *dl, const char *reason) {
    for (int i = 0; i < dl->n; i++) {
        struct surface *s = surface_for_image(dl->d[i].img);
        const struct droiddeck_color *c = s ? droiddeck_color_of(s->resource) : NULL;
        if (!c || !c->dataspace) continue;
        char name[160];
        describe(s, name, sizeof(name));
        droiddeck_color_frame_copied(name, reason);
    }
}

/* ---- the Wine desktop's wallpaper
 * In the Wayland session explorer's desktop window never gets a surface (winewayland does not manage the
 * desktop window and nothing calls banner_desktop_v1.set_desktop), so whatever Wine paints on it - the wallpaper
 * Winlator sets - is never shown and the area behind the windows was plain black. The app writes the very same
 * picture to <imagefs>/home/xuser/.cache/wallpaper.bmp (a 32-bit BMP, or a 1x1 one for a plain colour): it is
 * drawn here, under every window, until a real desktop surface exists. */
static struct vkp_image *g_wp_img;
static time_t g_wp_mtime;
static int64_t g_wp_next_check_ns;

static void wallpaper_path(char *out, size_t n) {
    const char *env = getenv("DROIDDECK_WALLPAPER");
    const char *rt = getenv("XDG_RUNTIME_DIR");
    out[0] = 0;
    if (env && *env) { snprintf(out, n, "%s", env); return; }
    if (rt && *rt) snprintf(out, n, "%s/../../home/xuser/.cache/wallpaper.bmp", rt); /* <imagefs>/usr/tmp */
}

static uint32_t le32(const uint8_t *p) { return p[0] | (p[1] << 8) | (p[2] << 16) | ((uint32_t)p[3] << 24); }

/* A BMP (24 or 32 bits, uncompressed, bottom-up or top-down) as an image the scene can draw. */
static struct vkp_image *wallpaper_load(const char *path) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long len = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (len < 54 || len > (64L << 20)) { fclose(f); return NULL; }
    uint8_t *buf = malloc((size_t)len);
    if (!buf || fread(buf, 1, (size_t)len, f) != (size_t)len) { free(buf); fclose(f); return NULL; }
    fclose(f);

    struct vkp_image *img = NULL;
    uint32_t off = le32(buf + 10), hdr = le32(buf + 14);
    int32_t w = (int32_t)le32(buf + 18), h = (int32_t)le32(buf + 22);
    int bpp = buf[28] | (buf[29] << 8);
    uint32_t comp = le32(buf + 30);
    int top_down = h < 0;
    if (top_down) h = -h;
    if (buf[0] != 'B' || buf[1] != 'M' || hdr < 40 || w <= 0 || h <= 0 || w > 8192 || h > 8192 ||
        (bpp != 24 && bpp != 32) || (comp != 0 && comp != 3)) goto out;
    size_t row = ((size_t)w * (bpp / 8) + 3) & ~(size_t)3;
    if ((size_t)off + row * (size_t)h > (size_t)len) goto out;
    uint32_t *px = malloc((size_t)w * h * 4);
    if (!px) goto out;
    for (int y = 0; y < h; y++) {
        const uint8_t *src = buf + off + row * (size_t)(top_down ? y : h - 1 - y);
        uint32_t *dst = px + (size_t)y * w;
        for (int x = 0; x < w; x++, src += bpp / 8)
            dst[x] = 0xFF000000u | ((uint32_t)src[2] << 16) | ((uint32_t)src[1] << 8) | src[0]; /* B8G8R8A8 */
    }
    img = vkp_image_create_shm(w, h);
    if (img) vkp_image_upload_shm(img, px, w * 4);
    free(px);
out:
    free(buf);
    return img;
}

/* The wallpaper image, loaded on first use and again when the file changes (checked every 2 s). */
static struct vkp_image *wallpaper_current(void) {
    const int64_t now = now_ns();
    char path[512];
    struct stat st;
    if (now < g_wp_next_check_ns) return g_wp_img;
    g_wp_next_check_ns = now + 2000000000LL;
    if (vkp_ready() != 0) { g_wp_next_check_ns = 0; return g_wp_img; }
    wallpaper_path(path, sizeof(path));
    if (!path[0] || stat(path, &st) != 0) return g_wp_img;
    if (g_wp_img && st.st_mtime == g_wp_mtime) return g_wp_img;
    struct vkp_image *img = wallpaper_load(path);
    g_wp_mtime = st.st_mtime;
    if (img) {
        if (g_wp_img) vkp_image_destroy(g_wp_img);
        g_wp_img = img;
        droiddeck_log("desktop", "wallpaper %dx%d from %s", vkp_image_width(img), vkp_image_height(img), path);
    } else {
        droiddeck_log("desktop", "wallpaper %s could not be read: the area behind the windows stays black", path);
    }
    return g_wp_img;
}

/* Under every draw of the scene, stretched over it - unless a window already covers the whole scene (a game),
 * which keeps its own paths (zero-copy layer, effects) exactly as they were. */
static void scene_add_wallpaper(struct draw_list *dl, int w, int h) {
    struct vkp_image *wp;
    if (g_desktop || g_hide_shell || w <= 0 || h <= 0 || !wine_shell_connected()) return;
    if (!(wp = wallpaper_current())) return;
    for (int i = 0; i < dl->n; i++) {
        const struct vkp_draw *d = &dl->d[i];
        if (!d->blend && d->dx <= 0 && d->dy <= 0 && d->dx + d->dw >= w && d->dy + d->dh >= h) return;
    }
    if (dl->n == dl->cap) {
        int cap = dl->cap ? dl->cap * 2 : 32;
        struct vkp_draw *d = realloc(dl->d, (size_t)cap * sizeof(*d));
        if (!d) return;
        dl->d = d;
        dl->cap = cap;
    }
    memmove(dl->d + 1, dl->d, (size_t)dl->n * sizeof(*dl->d));
    dl->d[0] = (struct vkp_draw){wp, 0, 0, (float)vkp_image_width(wp), (float)vkp_image_height(wp), 0, 0, w, h, 0};
    dl->n++;
}

/* How long an empty scene keeps the previous picture on screen (see render_scene). */
#define BLANK_SCENE_GRACE_NS 300000000LL

static void render_scene(void) {
    struct draw_list dl = {0};
    struct surface *s;
    int w, h;
    /* Every ring slot is still on the GPU (it is shared with the game): draw nothing now and look again on
     * the next tick - the compositor thread keeps serving clients, input and ticks instead of waiting. */
    if (vkp_ring_full()) {
        g_dirty = 1;
        schedule_render();
        return;
    }
    const int64_t t_scene = now_ns();
    int copy = 0; /* this scene went through the screen swapchain (the perf line's "copy") */

    g_dirty = 0;
    g_hud_fresh = 0;
    g_hdr_unimported = NULL; /* found again while the scene is built (HDR gate open only) */
    wl_list_for_each(s, &g_surfaces, link) s->drawn = 0;
    scene_size(&w, &h);
    layout_toplevels();
    stack_taskbar();
    if (w != g_scene_w || h != g_scene_h) {
        if (g_desktop) droiddeck_log("desktop", "size %dx%d", w, h);
        else droiddeck_log("desktop", "no desktop: showing %dx%d (largest window)", w, h);
        g_scene_w = w;
        g_scene_h = h;
        /* The app (touch mapping, cursor overlay) reads this from its own thread: without a desktop the
         * scene follows the largest window, so a dialog taller than the main window changes it. */
        __atomic_store_n(&g_scene_pub_w, w, __ATOMIC_RELAXED);
        __atomic_store_n(&g_scene_pub_h, h, __ATOMIC_RELAXED);
    }
    layers_add(&dl, ZWLR_LAYER_SHELL_V1_LAYER_BACKGROUND, ZWLR_LAYER_SHELL_V1_LAYER_BOTTOM);
    if (g_desktop && !g_hide_shell) add_tree(&dl, g_desktop, 0, 0, 0);
    wl_list_for_each(s, &g_toplevels, toplevel_link) {
        if (g_desktop && !s->placed) continue; /* wait for its position */
        if (g_hide_shell && !strcmp(client_name(wl_resource_get_client(s->resource)), "explorer.exe")) continue;
        add_tree(&dl, s, s->placed ? s->x : 0, s->placed ? s->y : 0, 0);
    }
    layers_add(&dl, ZWLR_LAYER_SHELL_V1_LAYER_TOP, ZWLR_LAYER_SHELL_V1_LAYER_OVERLAY);

    /* A scene with nothing to draw right after one that had content is almost always a window change
     * in flight (the old toplevel unmapped or re-attached a buffer a moment before the new one maps,
     * a surface swapped its buffer type): drawing it clears the whole screen to black for one refresh.
     * Keep the last picture on screen for a short grace period instead; if the scene is still empty
     * after it, the black frame is drawn as before. */
    {
        static int64_t last_content_ns;
        const int64_t now = now_ns();
        if (dl.n > 0) last_content_ns = now;
        else if (last_content_ns && now - last_content_ns < BLANK_SCENE_GRACE_NS) {
            free(dl.d);
            g_dirty = 1; /* the next vsync tick looks again */
            schedule_render();
            return;
        }
    }

    scene_add_wallpaper(&dl, w, h);

    int rendered = 0;
    /* Soft Stretch memakai compositor pass seperti efek layar: layer zero-copy tidak bisa melebarkan non-linear. */
    int fx_on = vkp_effects_active() || vkp_soft_stretch_active();
    int framegen = vkp_framegen_active();
    /* HDR (see hdr_plan): route 0 = the old paths below; 1 / 2 = composed; 3 = layer only, effects and
     * frame generation skipped. Always 0 while the HDR gate is closed: nothing changes for that session. */
    struct hdr_scene hs;
    int hdr_route = hdr_plan(&dl, w, h, fx_on, framegen, &hs);
    const char *hdr_copy = NULL;           /* why this scene's HDR frames (if any) took the copy path */
    if (droiddeck_color_hdr_open()) {
        hdr_note_route(hdr_route, &hs);
        hdr_note_precedence(hdr_route == 3 ? hs.who : NULL, fx_on, framegen);
    }
    if (hdr_route == 3) { fx_on = 0; framegen = 0; }
    if (hdr_route == 1) {
        static int fell_back;
        vkp_apply_window_request();
        sc_layer_hide_overlay();
        if (sc_layer_present_hdr_scene(dl.d, dl.n, &hs.hf, w, h, hs.color) == 0) {
            rendered = vkp_base_black(w, h) == 0; /* black under the composed picture, presented only when it is not already */
            if (fell_back) { fell_back = 0; droiddeck_log("color", "the composed picture is on the game's display layer again"); }
        } else {
            hdr_route = 2; /* no layer this frame: the picture goes through the swapchain instead */
            if (!fell_back) {
                fell_back = 1;
                droiddeck_log("color", "the composed picture could not go on the game's display layer (no layer, or the "
                           "10-bit pass failed): it goes through the screen swapchain instead until that changes");
            }
        }
    }
    if (hdr_route == 2) {
        int how = 0;
        sc_layer_hide();
        rendered = vkp_render_hdr(w, h, dl.d, dl.n, &hs.hf, &how) == 0;
        copy = 1;
        if (rendered && how == 1) droiddeck_color_frame_shown(hs.color, DROIDDECK_HDR_SWAPCHAIN, 0);
        else if (rendered && how == 2) droiddeck_color_frame_shown(hs.color, DROIDDECK_HDR_TONEMAPPED, 0);
        else if (rendered) hdr_copy = "the HDR composition pass is unavailable on this driver";
    }
    if (hdr_route == 0 || hdr_route == 3) {
    /* What still forces the whole scene back through the compositor pass (and so through the app's
     * own swapchain), and what no longer does:
     *   - frame generation ALWAYS does: its extra frames each need a present of their own on
     *     consecutive vblanks, and a display layer latches one buffer per refresh;
     *   - screen effects do NOT any more when the game is alone on screen - the chain runs and its
     *     result is copied into the game layer's own gralloc buffer (sc_layer_present_pass), so the
     *     game keeps its layer and the display does the scene -> output mapping;
     *   - screen effects DO when a window is drawn above the game: the chain has to see the whole
     *     scene to look the way it does on the copy path, and here the game is only part of it. */
    const int pass_on = fx_on || framegen;
    int li = (g_zero_copy && !framegen) ? layer_candidate(&dl, w, h) : -1;
    int over = li >= 0 ? dl.n - 1 - li : 0; /* draws above the fullscreen game (0 or 1) */
    const int fx_blocks = (li >= 0 && fx_on && over > 0);
    if (fx_blocks) { li = -1; over = 0; }
    /* A window above the game needs a SECOND display layer, and on some displays that costs the
     * hardware composition the first layer was worth having (sc_layer_overlay_affordable). Where it
     * does, the whole scene goes down the copy path exactly as it did before the layer set existed.
     * Decided HERE, before the game is committed to a layer: deciding it after the present would
     * show the game layer and hide it again on every frame. */
    const int ov_blocks = (li >= 0 && over > 0 && !fx_blocks && !sc_layer_overlay_affordable());
    if (ov_blocks) { li = -1; over = 0; }
    const int blocked = framegen ? 1 : (fx_blocks ? 2 : (ov_blocks ? 3 : 0));
    if (g_zero_copy && blocked != g_zero_copy_paused) {
        g_zero_copy_paused = blocked;
        if (blocked == 1)
            droiddeck_log("framegen", "zero-copy paused: frame generation needs the compositor pass");
        else if (blocked == 2)
            droiddeck_log("effects", "zero-copy paused: a window above the game needs the compositor pass for the whole scene");
        else if (blocked == 3)
            droiddeck_log("layer", "zero-copy paused: a window above the game would need a second display layer, "
                                "which this display cannot compose in hardware - whole scene on the copy path");
        else
            droiddeck_log("effects", "zero-copy resumed: the game is back on its own display layer");
    }
    struct surface *ls = li >= 0 ? surface_for_image(dl.d[li].img) : NULL;
    /* A frame this renderer could not import can only be shown on the layer, effects or not. */
    if (li < 0) ls = ahb_layer_only_candidate(w, h);
    /* HDR: the same, for a game's SUBSURFACE swapchain whose 10-bit frame the compositor could not
     * import (NULL whenever the HDR gate is closed - nothing is ever noted then). */
    if (li < 0 && !ls) ls = hdr_unimported_fullscreen(&dl, w, h);
    if (ls && pass_on && li < 0 && !g_zero_copy_fx_skip_said) {
        g_zero_copy_fx_skip_said = 1;
        droiddeck_log(framegen ? "framegen" : "effects",
                   "the game's frames cannot be imported by the compositor: shown zero-copy, %s skipped",
                   framegen ? "frame generation" : "effects");
    }
    if (li >= 0 || ls) {
        /* Layer mode: the fullscreen window goes on the game layer and (at most) one window above
         * it on the overlay layer; whatever is under the game is hidden by it, so the screen
         * surface only needs to be black. The game's frame goes on its layer as is when it is one
         * of the game's own AHardwareBuffers (zero-copy, ahb_swapchain.c), through the effects
         * chain's result when a Look is on, else through one blit into the pool. If a layer can't
         * take its frame, the whole scene is drawn the usual way. */
        /* The layers go up FIRST and the base surface's black frame is presented after them. The
         * order matters: a present holds an acquired swapchain image, and the acquire semaphore is
         * a vblank gate - putting the effects chain or the layer transaction behind it costs a
         * whole refresh (measured on the Pocket FIT: 72 fps that way, 111 fps this way, with Retro
         * CRT at 1920x1080). The window request the app may have left is applied here instead,
         * since vkp_render no longer runs before the layer path. */
        vkp_apply_window_request();
        int r = -1;
        /* The game's own buffer can only go on the layer AS IS - with a Look on, the frame has to
         * go through the chain first, so the raw buffer is skipped in favour of the pass (a frame
         * this renderer could not import has no draw, li < 0, and stays zero-copy with the effects
         * skipped, said once above). */
        if (!(fx_on && li >= 0) && ls && ls->dmabuf_buf && ahb_swapchain_has_ahb(ls->dmabuf_buf))
            r = ahb_swapchain_present(ls->dmabuf_buf, ls, w, h);
        if (r != 0 && li >= 0)
            r = fx_on ? sc_layer_present_pass(&dl.d[li], 1, w, h)
                      : sc_layer_present(dl.d[li].img, w, h, ls ? droiddeck_surface_color(ls) : NULL);
        if (r == 0) {
            if (ls) ls->drawn = 1;
            /* The one window above the game keeps the game off the copy path entirely: it goes on
             * its own layer, cropped and placed by the display. */
            int go[8], ov = 0;
            if (over == 1 && li >= 0 && vkp_map_draw(&dl.d[li + 1], go))
                ov = sc_layer_present_overlay(dl.d[li + 1].img, go, dl.d[li + 1].blend) == 0 ? 1 : -1;
            if (ov <= 0) sc_layer_hide_overlay();
            if (ov < 0) { /* the overlay layer refused it: draw the whole scene the old way */
                sc_layer_hide();
                rendered = vkp_render(w, h, dl.d, dl.n) == 0;
                copy = 1;
                hdr_copy = "the overlay layer refused the window above it";
            } else {
                /* Black under the opaque layers. It is a plain black frame (no effects, no frame
                 * generation on it: they would only run on black), and it is presented only when the
                 * base surface does not already show one - entering layer mode, after a copy-path or
                 * frame-generation frame, after a swapchain rebuild. Every other layer frame draws and
                 * presents nothing here: the display layers are all that changes on screen. This loop
                 * is paced by the Choreographer's ticks (on_vsync), not by this present. */
                rendered = vkp_base_black(w, h) == 0;
            }
        } else {
            rendered = vkp_render(w, h, dl.d, dl.n) == 0;
            copy = 1;
            hdr_copy = "its display layer was unavailable this frame";
        }
    } else {
        sc_layer_hide();
        rendered = vkp_render(w, h, dl.d, dl.n) == 0;
        copy = 1;
        hdr_copy = ov_blocks ? "a window is above it and this display cannot compose a second layer in hardware"
                 : fx_blocks ? "a window is above it and screen effects need the whole scene"
                 : !g_zero_copy ? "zero-copy presentation is off"
                 : framegen ? "frame generation needs the compositor pass"
                 : "it is not the one fullscreen window (only that one gets its own display layer)";
    }
    } /* routes 0 and 3 */
    free(hs.is_hdr);
    if (hdr_copy && rendered && droiddeck_color_hdr_open()) hdr_count_copied(&dl, hdr_copy);
    if (rendered) {
        int64_t t = presented_ns(t_scene);
        g_stat_frames++;
        /* Gap to the previous scene in refreshes, only for scenes a tick started (not timer renders). */
        if (g_tick_vsync_ns && t_scene - g_last_vsync_ns < (int64_t)nominal_refresh_ns()) {
            if (g_pace_prev_scene_ns && g_tick_vsync_ns > g_pace_prev_scene_ns) {
                const int64_t refresh = (int64_t)nominal_refresh_ns();
                int64_t k = (g_tick_vsync_ns - g_pace_prev_scene_ns + refresh / 2) / refresh;
                if (k < 1) k = 1;
                g_pace.scene_gap[k > 4 ? 3 : (int)k - 1]++;
            }
            g_pace_prev_scene_ns = g_tick_vsync_ns;
        }
        /* A surface outside the scene (role-less, not placed yet, a hidden helper window such
         * as wined3d's device window) was not shown, so its feedback is discarded rather than
         * left pending: a FIFO present waits on it, and a client blocked there never commits
         * again. */
        wl_list_for_each(s, &g_surfaces, link) {
            if (s->drawn) feedback_present_all(&s->feedback, t);
            else feedback_discard_all(&s->feedback);
        }
        fire_all_frames();
    } else {
        /* No output surface yet (or it went away): keep clients paced without it, now and on a
         * timer that re-arms itself until a window is back (see pace_without_output). */
        pace_without_output();
        if (!g_frame_timer)
            g_frame_timer = wl_event_loop_add_timer(wl_display_get_event_loop(g_display),
                                                    on_frame_timer, NULL);
        if (g_frame_timer) wl_event_source_timer_update(g_frame_timer, 16);
    }
    free(dl.d);
    wl_display_flush_clients(g_display);
    if (rendered && copy) g_perf.copy_scenes++;
    g_perf.scenes++;
    const int64_t scene_ns = now_ns() - t_scene;
    g_perf.scene_ns += scene_ns;
    if (scene_ns > g_perf.scene_max_ns) g_perf.scene_max_ns = scene_ns;
    if (scene_ns > (int64_t)nominal_refresh_ns()) {
        g_pace.overruns++;
        if (g_pace.hitches_logged < PACE_HITCH_CAP) {
            g_pace.hitches_logged++;
            droiddeck_log("hitch", "a scene took %.1f ms to draw and present (a refresh is %.1f ms): "
                       "the compositor thread, the GPU or the swapchain made a refresh late",
                       (double)scene_ns / 1e6, (double)nominal_refresh_ns() / 1e6);
        }
    }
}

static int on_fallback_timer(void *data) {
    g_fallback_armed = 0;
    if (g_dirty) render_scene();
    return 0;
}

static void schedule_render(void) {
    g_dirty = 1;
    if (!g_display) return;
    /* With vsync ticks flowing the next tick renders; otherwise render on a timer. A swapchain that does not wait
     * for the vblank (mailbox, immediate) renders as soon as a client committed, without waiting for the next tick:
     * lower latency, and mailbox keeps showing only the newest frame. Not with frame generation: its presents are
     * spaced onto the vblanks. */
    const int uncapped = vkp_present_uncapped() && !vkp_framegen_active();
    if (!uncapped && g_last_vsync_ns && now_ns() - g_last_vsync_ns < 100000000LL) return;
    if (g_fallback_armed) return;
    if (!g_fallback_timer)
        g_fallback_timer = wl_event_loop_add_timer(wl_display_get_event_loop(g_display),
                                                   on_fallback_timer, NULL);
    if (!g_fallback_timer) return;
    g_fallback_armed = 1;
    wl_event_source_timer_update(g_fallback_timer, uncapped ? 1 : 8);
}

/* With frame generation on, every scene is the engine's next source frame, so one drawn for
 * another window (Steam's overlay) counted as a game frame and took its present slots. Such a
 * change waits for the game's next frame, unless the game has been still for 100 ms. */
static int scene_waits_for_game(int64_t now) {
    return g_hud_surface && !g_hud_fresh && now - g_hud_last_ns < 100000000LL && vkp_framegen_active();
}

/* A screen refresh (Choreographer tick): draw the newest state once. */
static void on_vsync(int64_t frame_time_ns) {
    /* Two ticks for one refresh (the app side must never send them, but a stale callback chain once did)
     * would render and present the scene twice per frame: drop the repeat. */
    if (frame_time_ns && frame_time_ns == g_tick_vsync_ns) return;
    int64_t now = now_ns();
    g_perf.ticks++;
    if (frame_time_ns > 0 && now - frame_time_ns >= 0 && now - frame_time_ns < 1000000000LL) {
        const int64_t lat = now - frame_time_ns;
        const int64_t refresh = (int64_t)nominal_refresh_ns();
        g_pace.ticks++;
        g_pace.lat_sum += lat;
        if (lat > g_pace.lat_max) g_pace.lat_max = lat;
        if (lat > 4000000LL) g_pace.late4++;
        if (lat > 8000000LL) g_pace.late8++;
        if (g_pace_prev_frame_ns && frame_time_ns > g_pace_prev_frame_ns) {
            const int64_t gap = frame_time_ns - g_pace_prev_frame_ns;
            if (gap > g_pace.gap_max) g_pace.gap_max = gap;
            if (gap * 2 > refresh * 3 && gap < 1000000000LL) /* more than 1.5 refreshes */
                g_pace.missed += (unsigned)((gap + refresh / 2) / refresh) - 1;
        }
        g_pace_prev_frame_ns = frame_time_ns;
        if ((lat > 6000000LL) && g_pace.hitches_logged < PACE_HITCH_CAP) {
            g_pace.hitches_logged++;
            droiddeck_log("hitch", "a vsync tick reached the compositor %.1f ms after its refresh (refresh %.1f ms): "
                       "the UI/Choreographer thread or this thread was busy", (double)lat / 1e6, (double)refresh / 1e6);
        }
    }
    if (g_last_vsync_ns) {
        int64_t d = now - g_last_vsync_ns;
        if (d > 3000000LL && d < 40000000LL) g_refresh_ns = (g_refresh_ns * 7 + d) / 8;
    }
    g_last_vsync_ns = now;
    g_tick_vsync_ns = frame_time_ns;
    /* The app's surface may have been replaced or taken away since the last frame: apply that now
     * (the app never waits for us), and redraw the scene onto a new one. */
    if (vkp_apply_window_request()) g_dirty = 1;
    /* A screen-effect setting changed (JNI, any thread): redraw so it shows on a static scene too. */
    if (vkp_effects_sync()) g_dirty = 1;
    if (g_dirty && !scene_waits_for_game(now)) render_scene();
}

/* ------------------------------------------------------------------ wl_seat */

static uint32_t now_ms(void) {
    struct timespec ts; clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint32_t)(ts.tv_sec * 1000 + ts.tv_nsec / 1000000);
}

/* wl_pointer.set_cursor: the client tells us its pointer image, or asks for none. A NULL surface
 * means "no cursor" and is authoritative. The surface itself is snapshotted on its next commit. */
static void pointer_set_cursor(struct wl_client *c, struct wl_resource *r, uint32_t serial,
                               struct wl_resource *surface, int32_t hx, int32_t hy) {
    /* Only the client the pointer is over may change the image (what weston and wlroots enforce with the
     * enter serial). Every Wine process has its own wl_pointer and keeps calling set_cursor, also with a
     * NULL surface (explorer.exe hiding its own cursor) while the pointer is over the game: that hid or
     * replaced the game's cursor. During a window drag the pointer has no focus (see drag_begin) and
     * Wine sets its cursor again on the enter that ends it. */
    struct seat_pointer *sp = NULL;
    for (int i = 0; i < g_nptrs; i++)
        if (g_ptrs[i].ptr == r) { sp = &g_ptrs[i]; break; }
    if (!sp || !sp->focus) {
        static int ignored;
        if (ignored < 20) {
            pid_t pid = 0; uid_t uid; gid_t gid;
            wl_client_get_credentials(c, &pid, &uid, &gid);
            droiddeck_log("cursor", "set_cursor %s ignored: pid %d does not hold the pointer",
                          surface ? "image" : "hide", (int)pid);
            ignored++;
        }
        return;
    }
    if (!surface) {
        /* Only demote the current cursor surface when it is this client's own. */
        if (g_cursor_surface && wl_resource_get_client(g_cursor_surface->resource) == c)
            g_cursor_surface->role = ROLE_NONE;
        g_cursor_surface = NULL;
        /* Wine's shell (taskbar, start menu) is never a game that wants no pointer: its thread has a NULL cursor
         * until it sets one, and hiding it made the pointer vanish over the start button. Show the arrow. */
        if (!strcmp(client_name(c), "explorer.exe")) cursor_publish_default();
        else cursor_publish_hidden();
        return;
    }
    struct surface *s = wl_resource_get_user_data(surface);
    if (!s) return;
    if (s->role != ROLE_NONE && s->role != ROLE_CURSOR) return;  /* already has another role */
    s->role = ROLE_CURSOR;
    g_cursor_surface = s;
    g_cursor_hx = hx;
    g_cursor_hy = hy;
    /* Its content may already be committed: wlroots' Wayland backend attaches and commits the
     * cursor surface first and sets it as the pointer after, and sets it again with nothing new
     * committed each time the pointer re-enters. */
    struct wl_resource *buffer = surface_take_idle(s);
    if (buffer) {
        cursor_publish_buffer(s, buffer);
        wl_buffer_send_release(buffer);
    } else if (g_cursor_shown == s) {
        cursor_publish_shown();
    }
}
static void pointer_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct wl_pointer_interface pointer_impl = {
    .set_cursor = pointer_set_cursor, .release = pointer_release,
};
static void pointer_res_destroy(struct wl_resource *r) {
    constraints_pointer_gone(r);
    relative_pointers_pointer_gone(r);
    for (int i = 0; i < g_nptrs; i++)
        if (g_ptrs[i].ptr == r) { g_ptrs[i] = g_ptrs[--g_nptrs]; break; }
}

static void keyboard_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct wl_keyboard_interface keyboard_impl = { .release = keyboard_release };
static void keyboard_res_destroy(struct wl_resource *r) {
    for (int i = 0; i < g_nkbs; i++)
        if (g_kbs[i].kb == r) { g_kbs[i] = g_kbs[--g_nkbs]; break; }
}
static void touch_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct wl_touch_interface touch_impl = { .release = touch_release };
static void touch_res_destroy(struct wl_resource *r) {
    for (int i = 0; i < g_ntouches; i++)
        if (g_touches[i].touch == r) { g_touches[i] = g_touches[--g_ntouches]; break; }
}

static void seat_get_pointer(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *p = wl_resource_create(c, &wl_pointer_interface, wl_resource_get_version(r), id);
    if (!p) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(p, &pointer_impl, NULL, pointer_res_destroy);
    if (g_nptrs < MAX_PTRS) { g_ptrs[g_nptrs].ptr = p; g_ptrs[g_nptrs].focus = NULL; g_nptrs++; }
}
static void seat_get_keyboard(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *k = wl_resource_create(c, &wl_keyboard_interface, wl_resource_get_version(r), id);
    if (!k) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(k, &keyboard_impl, NULL, keyboard_res_destroy);
    if (g_nkbs < MAX_PTRS) { g_kbs[g_nkbs].kb = k; g_kbs[g_nkbs].focus = NULL; g_nkbs++; }
    /* Send the xkb keymap the app extracted to $XDG_RUNTIME_DIR/keymap.xkb. Without a keymap the
     * client can't interpret our evdev key codes. */
    const char *rt = getenv("XDG_RUNTIME_DIR");
    char path[512];
    snprintf(path, sizeof(path), "%s/keymap.xkb", rt ? rt : ".");
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd >= 0) {
        struct stat st;
        if (fstat(fd, &st) == 0 && st.st_size > 0)
            wl_keyboard_send_keymap(k, WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1, fd, (uint32_t)st.st_size);
        close(fd);
    } else {
        WLOGE("keymap open failed: %s", path);
    }
    if (wl_resource_get_version(k) >= WL_KEYBOARD_REPEAT_INFO_SINCE_VERSION)
        wl_keyboard_send_repeat_info(k, 25, 500);
}
static void seat_get_touch(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct wl_resource *t = wl_resource_create(c, &wl_touch_interface, wl_resource_get_version(r), id);
    if (!t) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(t, &touch_impl, NULL, touch_res_destroy);
    if (g_ntouches < MAX_PTRS) {
        g_touches[g_ntouches].touch = t;
        g_touches[g_ntouches].focus = NULL;
        g_ntouches++;
    }
}
static void seat_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct wl_seat_interface seat_impl = {
    .get_pointer = seat_get_pointer, .get_keyboard = seat_get_keyboard,
    .get_touch = seat_get_touch, .release = seat_release,
};
static void bind_seat(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_seat_interface, ver, id);
    wl_resource_set_implementation(r, &seat_impl, NULL, NULL);
    wl_seat_send_capabilities(r, WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_TOUCH);
    if (ver >= 2) wl_seat_send_name(r, "droiddeck-seat");
}

static struct seat_pointer *pointer_for(struct wl_client *client) {
    for (int i = 0; i < g_nptrs; i++)
        if (wl_resource_get_client(g_ptrs[i].ptr) == client) return &g_ptrs[i];
    return NULL;
}
static struct seat_keyboard *keyboard_for(struct wl_client *client) {
    for (int i = 0; i < g_nkbs; i++)
        if (wl_resource_get_client(g_kbs[i].kb) == client) return &g_kbs[i];
    return NULL;
}

/* A client may hold more than one wl_pointer/wl_keyboard: gamescope creates a second pair and
 * reads input on its own thread, so an event sent only to the first object is never seen.
 * Every delivery below walks all of the client's objects. */
#define for_each_pointer_of(client, sp) \
    for (int _i = 0; _i < g_nptrs; _i++) \
        if (((sp) = &g_ptrs[_i]), wl_resource_get_client((sp)->ptr) == (client))
#define for_each_keyboard_of(client, sk) \
    for (int _i = 0; _i < g_nkbs; _i++) \
        if (((sk) = &g_kbs[_i]), wl_resource_get_client((sk)->kb) == (client))
#define for_each_touch_of(client, st) \
    for (int _i = 0; _i < g_ntouches; _i++) \
        if (((st) = &g_touches[_i]), wl_resource_get_client((st)->touch) == (client))

/* Topmost window whose scene rectangle contains the point (no-desktop fallback). */
static struct surface *toplevel_at(double x, double y) {
    struct surface *s;
    wl_list_for_each_reverse(s, &g_toplevels, toplevel_link) {
        int w, h, sx = s->placed ? s->x : 0, sy = s->placed ? s->y : 0;
        surface_size(s, &w, &h);
        if (x >= sx && y >= sy && x < sx + w && y < sy + h) return s;
    }
    return NULL;
}

/* Raise a window to the top of the stack, then the dialogs that belong to it (set_parent) above it.
 * Without a Wine desktop nothing else reorders the windows: the one in front stayed in front when
 * the window behind it was clicked. */
static void raise_toplevel(struct surface *s, int depth) {
    struct surface *kids[16], *o;
    int n = 0;
    if (!s || !s->mapped || depth > 8) return;
    if (g_toplevels.prev != &s->toplevel_link) {
        wl_list_remove(&s->toplevel_link);
        wl_list_insert(g_toplevels.prev, &s->toplevel_link);
        schedule_render();
    }
    wl_list_for_each(o, &g_toplevels, toplevel_link)
        if (o != s && o->tl_parent == s && n < 16) kids[n++] = o;
    for (int i = 0; i < n; i++) raise_toplevel(kids[i], depth + 1);
    if (depth == 0) stack_taskbar(); /* the raised window and its dialogs stay under the taskbar */
}

/* What the pointer or a finger is over without a Wine desktop: top and overlay layer surfaces, then
 * the windows, then the bottom and background layers. */
static struct surface *surface_at(double x, double y) {
    struct surface *s = layer_at(x, y, ZWLR_LAYER_SHELL_V1_LAYER_OVERLAY, ZWLR_LAYER_SHELL_V1_LAYER_TOP);
    if (!s) s = toplevel_at(x, y);
    if (!s) s = layer_at(x, y, ZWLR_LAYER_SHELL_V1_LAYER_BOTTOM, ZWLR_LAYER_SHELL_V1_LAYER_BACKGROUND);
    return s;
}

static void pointer_focus(struct wl_resource *target, wl_fixed_t fx, wl_fixed_t fy) {
    struct wl_client *client = wl_resource_get_client(target);
    for (int i = 0; i < g_nptrs; i++) {
        if (!g_ptrs[i].focus || g_ptrs[i].focus == target) continue;
        wl_pointer_send_leave(g_ptrs[i].ptr, wl_display_next_serial(g_display), g_ptrs[i].focus);
        if (wl_resource_get_version(g_ptrs[i].ptr) >= WL_POINTER_FRAME_SINCE_VERSION)
            wl_pointer_send_frame(g_ptrs[i].ptr);
        g_ptrs[i].focus = NULL;
    }
    struct seat_pointer *sp;
    int entered = 0;
    for_each_pointer_of(client, sp) {
        if (sp->focus == target) continue;
        sp->focus = target;
        wl_pointer_send_enter(sp->ptr, wl_display_next_serial(g_display), target, fx, fy);
        entered = 1;
    }
    if (entered) {
        /* A new window under the pointer: the previous window's image (a resize arrow, an I-beam, a hidden
         * pointer) must not follow it. The client sets its own right after the enter; until then the app's
         * arrow is shown. */
        g_cursor_surface = NULL;
        cursor_publish_default();
        constraints_focus_entered(target, client);
    }
}

static void keyboard_focus(struct wl_resource *target) {
    struct wl_client *client = wl_resource_get_client(target);
    struct seat_keyboard *sk;
    int need = 0;
    for_each_keyboard_of(client, sk) if (sk->focus != target) need = 1;
    if (!need) return;
    for (int i = 0; i < g_nkbs; i++) {
        if (!g_kbs[i].focus || g_kbs[i].focus == target) continue;
        wl_keyboard_send_leave(g_kbs[i].kb, wl_display_next_serial(g_display), g_kbs[i].focus);
        g_kbs[i].focus = NULL;
    }
    struct wl_array keys;
    wl_array_init(&keys);
    for_each_keyboard_of(client, sk) {
        if (sk->focus == target) continue;
        sk->focus = target;
        wl_keyboard_send_enter(sk->kb, wl_display_next_serial(g_display), target, &keys);
        wl_keyboard_send_modifiers(sk->kb, wl_display_next_serial(g_display),
                                   g_mods_depressed, 0, g_mods_locked, 0);
    }
    wl_array_release(&keys);
    droiddeck_clipboard_keyboard_focus(client); /* wl_data_device selection follows focus */
}

/* ------------------------------------------------------------------ pointer constraints
 * zwp_pointer_constraints_v1 and zwp_relative_pointer_manager_v1: what winewayland uses for
 * SetCursorPos, ClipCursor and hidden-cursor (mouse-look) games.
 *
 * A lock freezes the pointer where it is: no wl_pointer.motion is sent while it holds, and
 * every input delta (a relative event from the app, or the difference between absolute
 * positions) reaches the locking program as zwp_relative_pointer_v1.relative_motion. A confine
 * clamps the pointer to the surface (and the program's region inside it). Relative motion is
 * also sent while unlocked, to any program holding a relative pointer.
 *
 * Input normally goes to the desktop surface; while a constraint holds, pointer focus moves
 * to the constrained surface, so the constraining program receives the events itself
 * (winewayland only enables relative motion for a window its pointer has entered). One
 * constraint holds at a time; a newer request ends the older one. A lock's cursor position
 * hint is applied on the surface's commit and is where the pointer ends up when the lock
 * ends (winewayland's SetCursorPos: lock, hint, commit, unlock). */

struct constraint {
    struct wl_list link;                    /* g_constraints */
    struct wl_resource *resource;           /* zwp_locked_pointer_v1 or zwp_confined_pointer_v1 */
    struct wl_resource *pointer;            /* the program's wl_pointer; NULL once released */
    struct surface *surface;                /* NULL once the surface is gone */
    int is_lock;
    uint32_t lifetime;
    int active;
    int defunct;                            /* a oneshot that ended, or surface/pointer gone */
    struct region region, pending_region;   /* confine area, surface-local; unset = whole surface */
    int pending_region_set;
    int hint_set, pending_hint_set;         /* lock: cursor position hint, surface-local */
    int gave_keys;                          /* the lock gave its window the keyboard (nobody had it) */
    double hint_x, hint_y, pending_hint_x, pending_hint_y;
};
static struct wl_list g_constraints;
static struct constraint *g_active_constraint;

struct relative_pointer {
    struct wl_list link;                    /* g_relative_pointers */
    struct wl_resource *resource;
    struct wl_resource *pointer;            /* the program's wl_pointer; NULL once released */
};
static struct wl_list g_relative_pointers;

/* Last pointer position in scene coordinates (buttons and scrolls from the app's X-server
 * input path arrive without one). */
static double g_ptr_x, g_ptr_y;
/* Last absolute input position: absolute input becomes deltas while the pointer is locked. */
static double g_raw_x, g_raw_y;
static int g_raw_valid;

/* JNI: the app switches its touch/mouse path to deltas while a lock holds and re-syncs its
 * pointer to x,y when it ends. */
extern void droiddeck_on_pointer_lock(int locked, int x, int y);

static void sync_lock_notify(void) {
    static int last;
    int locked = g_active_constraint && g_active_constraint->is_lock;
    if (locked == last) return;
    last = locked;
    droiddeck_on_pointer_lock(locked, (int)g_ptr_x, (int)g_ptr_y);
}

static void constraint_describe(const struct constraint *k, char *out, size_t size) {
    if (k->surface) describe(k->surface, out, size);
    else snprintf(out, size, "a closed window");
}

/* Scene position of the constrained surface. */
static void constraint_origin(const struct constraint *k, int *x, int *y) {
    *x = *y = 0;
    if (k->surface && k->surface != g_desktop && k->surface->placed) { *x = k->surface->x; *y = k->surface->y; }
}

/* Keep x,y (scene coordinates) inside the confine area. */
static void confine_clamp(const struct constraint *k, double *x, double *y) {
    int ox, oy, w, h, rx = 0, ry = 0, rw, rh;
    if (!k->surface) return;
    constraint_origin(k, &ox, &oy);
    surface_size(k->surface, &w, &h);
    rw = w; rh = h;
    if (k->region.set) {
        int x2 = rx + rw < k->region.x + k->region.w ? rx + rw : k->region.x + k->region.w;
        int y2 = ry + rh < k->region.y + k->region.h ? ry + rh : k->region.y + k->region.h;
        if (k->region.x > rx) rx = k->region.x;
        if (k->region.y > ry) ry = k->region.y;
        rw = x2 - rx; rh = y2 - ry;
    }
    if (rw <= 0 || rh <= 0) return;
    if (*x < ox + rx) *x = ox + rx;
    if (*x > ox + rx + rw - 1) *x = ox + rx + rw - 1;
    if (*y < oy + ry) *y = oy + ry;
    if (*y > oy + ry + rh - 1) *y = oy + ry + rh - 1;
}

static void constraint_send_state(struct constraint *k, int on) {
    if (k->is_lock) {
        if (on) zwp_locked_pointer_v1_send_locked(k->resource);
        else zwp_locked_pointer_v1_send_unlocked(k->resource);
    } else {
        if (on) zwp_confined_pointer_v1_send_confined(k->resource);
        else zwp_confined_pointer_v1_send_unconfined(k->resource);
    }
}

/* A constraint stops holding. tell_client = 0 when its resource is being destroyed. */
static void constraint_end(struct constraint *k, int tell_client, const char *why) {
    char name[160];
    if (!k->active) return;
    k->active = 0;
    if (g_active_constraint == k) g_active_constraint = NULL;
    if (k->lifetime == ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_ONESHOT) k->defunct = 1;
    if (k->is_lock && k->hint_set && k->surface) {
        int ox, oy;
        constraint_origin(k, &ox, &oy);
        g_ptr_x = ox + k->hint_x;
        g_ptr_y = oy + k->hint_y;
        /* The hint is used ONCE (wl_pointer set_cursor_position_hint is per request). A persistent lock that the game
         * releases and retakes (a menu opens, a button toggles mouse-look) kept its first hint, usually the window
         * centre from SetCursorPos(centre), and warped the cursor back there on every unlock. */
        k->hint_set = 0;
    }
    g_raw_valid = 0;
    if (k->gave_keys) {
        k->gave_keys = 0;
        for (int i = 0; i < g_nkbs; i++) {
            if (!k->surface || g_kbs[i].focus != k->surface->resource) continue;
            wl_keyboard_send_leave(g_kbs[i].kb, wl_display_next_serial(g_display), g_kbs[i].focus);
            g_kbs[i].focus = NULL;
        }
    }
    if (tell_client) constraint_send_state(k, 0);
    constraint_describe(k, name, sizeof(name));
    droiddeck_log("pointer", "%s: %s (%s), pointer at %d,%d", k->is_lock ? "unlocked" : "unconfined",
               name, why, (int)g_ptr_x, (int)g_ptr_y);
    sync_lock_notify();
}

static void constraint_activate(struct constraint *k) {
    char name[160];
    int ox, oy;
    if (k->active || k->defunct || !k->surface || !k->pointer) return;
    if (g_active_constraint && g_active_constraint != k)
        constraint_end(g_active_constraint, 1, "replaced by a newer request");
    k->active = 1;
    g_active_constraint = k;
    if (!k->is_lock) confine_clamp(k, &g_ptr_x, &g_ptr_y);
    /* Pointer focus follows the constraint: the program gets the events itself. */
    constraint_origin(k, &ox, &oy);
    pointer_focus(k->surface->resource, wl_fixed_from_double(g_ptr_x - ox), wl_fixed_from_double(g_ptr_y - oy));
    /* A locked pointer with no keyboard focus anywhere (a game started from the shell): the locked window
     * takes the keys, and gives them back when the lock ends. */
    int focused = 0;
    for (int i = 0; i < g_nkbs; i++) if (g_kbs[i].focus) focused = 1;
    if (k->is_lock && !focused && keyboard_for(wl_resource_get_client(k->surface->resource))) {
        keyboard_focus(k->surface->resource);
        k->gave_keys = 1;
    }
    constraint_send_state(k, 1);
    constraint_describe(k, name, sizeof(name));
    if (k->is_lock)
        droiddeck_log("pointer", "locked: %s (%s), pointer frozen at %d,%d", name,
                   k->lifetime == ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_ONESHOT ? "oneshot" : "persistent",
                   (int)g_ptr_x, (int)g_ptr_y);
    else if (k->region.set)
        droiddeck_log("pointer", "confined: %s (%s) to %dx%d at %d,%d of the window", name,
                   k->lifetime == ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_ONESHOT ? "oneshot" : "persistent",
                   k->region.w, k->region.h, k->region.x, k->region.y);
    else
        droiddeck_log("pointer", "confined: %s (%s) to the whole window", name,
                   k->lifetime == ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_ONESHOT ? "oneshot" : "persistent");
    sync_lock_notify();
    wl_display_flush_clients(g_display);
}

/* Pointer focus entered target: a persistent constraint waiting on it takes hold again. */
static void constraints_focus_entered(struct wl_resource *target, struct wl_client *client) {
    struct constraint *k;
    if (g_active_constraint) return;
    wl_list_for_each(k, &g_constraints, link) {
        if (k->active || k->defunct || !k->surface || !k->pointer) continue;
        if (k->surface->resource != target || wl_resource_get_client(k->pointer) != client) continue;
        constraint_activate(k);
        return;
    }
}

static void constraints_surface_gone(struct surface *s) {
    struct constraint *k;
    wl_list_for_each(k, &g_constraints, link) {
        if (k->surface != s) continue;
        constraint_end(k, 1, "window closed");
        k->surface = NULL;
        k->defunct = 1;
    }
}

static void constraints_pointer_gone(struct wl_resource *pointer) {
    struct constraint *k;
    wl_list_for_each(k, &g_constraints, link) {
        if (k->pointer != pointer) continue;
        constraint_end(k, 1, "pointer released");
        k->pointer = NULL;
        k->defunct = 1;
    }
}

/* Double-buffered state (position hint, confine region) applies on the surface's commit. */
static void constraints_surface_commit(struct surface *s) {
    struct constraint *k;
    wl_list_for_each(k, &g_constraints, link) {
        if (k->surface != s) continue;
        if (k->pending_hint_set) {
            k->hint_set = 1;
            k->hint_x = k->pending_hint_x;
            k->hint_y = k->pending_hint_y;
            k->pending_hint_set = 0;
            if (k->active && k->is_lock) {
                int ox, oy;
                constraint_origin(k, &ox, &oy);
                g_ptr_x = ox + k->hint_x;
                g_ptr_y = oy + k->hint_y;
                if (log_budget())
                    droiddeck_log("pointer", "position hint: pointer moved to %d,%d", (int)g_ptr_x, (int)g_ptr_y);
            }
        }
        if (k->pending_region_set) {
            k->region = k->pending_region;
            k->pending_region_set = 0;
            if (k->active && !k->is_lock) confine_clamp(k, &g_ptr_x, &g_ptr_y);
        }
    }
}

static void constraint_resource_destroy(struct wl_resource *r) {
    struct constraint *k = wl_resource_get_user_data(r);
    if (!k) return;
    constraint_end(k, 0, "released by the program");
    wl_list_remove(&k->link);
    free(k);
}

static void constraint_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void locked_pointer_set_cursor_position_hint(struct wl_client *c, struct wl_resource *r,
                                                    wl_fixed_t x, wl_fixed_t y) {
    struct constraint *k = wl_resource_get_user_data(r);
    if (!k) return;
    k->pending_hint_set = 1;
    k->pending_hint_x = wl_fixed_to_double(x);
    k->pending_hint_y = wl_fixed_to_double(y);
}
static void locked_pointer_set_region(struct wl_client *c, struct wl_resource *r, struct wl_resource *region) {
    /* A lock's region only says where it may take hold; a lock here takes hold anywhere. */
}
static const struct zwp_locked_pointer_v1_interface locked_pointer_impl = {
    .destroy = constraint_destroy_req,
    .set_cursor_position_hint = locked_pointer_set_cursor_position_hint,
    .set_region = locked_pointer_set_region,
};
static void confined_pointer_set_region(struct wl_client *c, struct wl_resource *r, struct wl_resource *region) {
    struct constraint *k = wl_resource_get_user_data(r);
    struct region *rg = region ? wl_resource_get_user_data(region) : NULL;
    if (!k) return;
    k->pending_region_set = 1;
    if (rg) k->pending_region = *rg;
    else memset(&k->pending_region, 0, sizeof(k->pending_region));
}
static const struct zwp_confined_pointer_v1_interface confined_pointer_impl = {
    .destroy = constraint_destroy_req,
    .set_region = confined_pointer_set_region,
};

static void constraint_create(struct wl_client *c, struct wl_resource *r, uint32_t id,
                              struct wl_resource *surface_res, struct wl_resource *pointer_res,
                              struct wl_resource *region_res, uint32_t lifetime, int is_lock) {
    struct surface *s = wl_resource_get_user_data(surface_res);
    struct constraint *k;
    struct wl_resource *res;
    char name[160];

    wl_list_for_each(k, &g_constraints, link) {
        if (k->defunct || k->surface != s || k->pointer != pointer_res) continue;
        wl_resource_post_error(r, ZWP_POINTER_CONSTRAINTS_V1_ERROR_ALREADY_CONSTRAINED,
                               "the surface already has a pointer constraint for this pointer");
        return;
    }
    res = wl_resource_create(c, is_lock ? &zwp_locked_pointer_v1_interface : &zwp_confined_pointer_v1_interface,
                             wl_resource_get_version(r), id);
    if (!res || !(k = calloc(1, sizeof(*k)))) { wl_client_post_no_memory(c); return; }
    k->resource = res;
    k->pointer = pointer_res;
    k->surface = s;
    k->is_lock = is_lock;
    k->lifetime = lifetime == ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_PERSISTENT
                  ? ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_PERSISTENT : ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_ONESHOT;
    if (!is_lock && region_res) {
        struct region *rg = wl_resource_get_user_data(region_res);
        if (rg) k->region = *rg;
    }
    wl_resource_set_implementation(res, is_lock ? (const void *)&locked_pointer_impl : (const void *)&confined_pointer_impl,
                                   k, constraint_resource_destroy);
    wl_list_insert(g_constraints.prev, &k->link);
    if (!s) { k->defunct = 1; return; }
    constraint_describe(k, name, sizeof(name));
    droiddeck_log("pointer", "%s requested by %s for %s", is_lock ? "lock" : "confine", client_name(c), name);
    constraint_activate(k);
}

static void pointer_constraints_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void pointer_constraints_lock_pointer(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                             struct wl_resource *surface, struct wl_resource *pointer,
                                             struct wl_resource *region, uint32_t lifetime) {
    constraint_create(c, r, id, surface, pointer, region, lifetime, 1);
}
static void pointer_constraints_confine_pointer(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                                struct wl_resource *surface, struct wl_resource *pointer,
                                                struct wl_resource *region, uint32_t lifetime) {
    constraint_create(c, r, id, surface, pointer, region, lifetime, 0);
}
static const struct zwp_pointer_constraints_v1_interface pointer_constraints_impl = {
    .destroy = pointer_constraints_destroy,
    .lock_pointer = pointer_constraints_lock_pointer,
    .confine_pointer = pointer_constraints_confine_pointer,
};
static void bind_pointer_constraints(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &zwp_pointer_constraints_v1_interface, ver, id);
    if (!r) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(r, &pointer_constraints_impl, NULL, NULL);
}

/* --- relative pointers --- */

static void relative_pointer_resource_destroy(struct wl_resource *r) {
    struct relative_pointer *rp = wl_resource_get_user_data(r);
    if (!rp) return;
    droiddeck_log("pointer", "relative pointer released by %s", client_name(wl_resource_get_client(r)));
    wl_list_remove(&rp->link);
    free(rp);
}
static void relative_pointer_destroy_req(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static const struct zwp_relative_pointer_v1_interface relative_pointer_impl = {
    .destroy = relative_pointer_destroy_req,
};

static void relative_pointer_manager_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void relative_pointer_manager_get(struct wl_client *c, struct wl_resource *r, uint32_t id,
                                         struct wl_resource *pointer) {
    struct wl_resource *res = wl_resource_create(c, &zwp_relative_pointer_v1_interface, wl_resource_get_version(r), id);
    struct relative_pointer *rp;
    if (!res || !(rp = calloc(1, sizeof(*rp)))) { wl_client_post_no_memory(c); return; }
    rp->resource = res;
    rp->pointer = pointer;
    wl_resource_set_implementation(res, &relative_pointer_impl, rp, relative_pointer_resource_destroy);
    wl_list_insert(g_relative_pointers.prev, &rp->link);
    droiddeck_log("pointer", "relative pointer created for %s (motion arrives as deltas)", client_name(c));
}
static const struct zwp_relative_pointer_manager_v1_interface relative_pointer_manager_impl = {
    .destroy = relative_pointer_manager_destroy,
    .get_relative_pointer = relative_pointer_manager_get,
};
static void bind_relative_pointer_manager(struct wl_client *c, void *data, uint32_t ver, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &zwp_relative_pointer_manager_v1_interface, ver, id);
    if (!r) { wl_client_post_no_memory(c); return; }
    wl_resource_set_implementation(r, &relative_pointer_manager_impl, NULL, NULL);
}

static void relative_pointers_pointer_gone(struct wl_resource *pointer) {
    struct relative_pointer *rp;
    wl_list_for_each(rp, &g_relative_pointers, link)
        if (rp->pointer == pointer) rp->pointer = NULL;
}

/* relative_motion to every relative pointer of the program owning the focus (winewayland wants
 * it whenever it holds one, locked or not). Returns whether any was sent. */
static int send_relative_motion(struct wl_client *client, double dx, double dy) {
    struct relative_pointer *rp;
    struct timespec ts;
    uint64_t ut;
    int sent = 0;
    if (dx == 0 && dy == 0) return 0;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    ut = (uint64_t)ts.tv_sec * 1000000ULL + (uint64_t)ts.tv_nsec / 1000;
    wl_list_for_each(rp, &g_relative_pointers, link) {
        if (!rp->pointer || wl_resource_get_client(rp->pointer) != client) continue;
        zwp_relative_pointer_v1_send_relative_motion(rp->resource, (uint32_t)(ut >> 32), (uint32_t)ut,
                                                     wl_fixed_from_double(dx), wl_fixed_from_double(dy),
                                                     wl_fixed_from_double(dx), wl_fixed_from_double(dy));
        sent = 1;
    }
    return sent;
}

/* ------------------------------------------------------------------ window drag (move / resize)
 * xdg_toplevel.move and .resize: Wine draws its own title bar and borders, and asks the compositor
 * to run the drag. The compositor takes the pointer (the client is sent a leave), moves or
 * resizes until the button is let go, then gives the pointer back with the release. Only without
 * a Wine desktop: with one, the desktop surface places the windows itself. */
static struct {
    struct surface *s;
    int resizing;
    uint32_t edges;                  /* XDG_TOPLEVEL_RESIZE_EDGE_* bits: 1 top, 2 bottom, 4 left, 8 right */
    double px, py;                   /* the pointer when the drag began */
    int x, y, w, h;                  /* the window then */
    int cw, ch;                      /* the last size sent while resizing */
} g_drag;

static void pointer_unfocus(void) {
    for (int i = 0; i < g_nptrs; i++) {
        if (!g_ptrs[i].focus) continue;
        wl_pointer_send_leave(g_ptrs[i].ptr, wl_display_next_serial(g_display), g_ptrs[i].focus);
        if (wl_resource_get_version(g_ptrs[i].ptr) >= WL_POINTER_FRAME_SINCE_VERSION)
            wl_pointer_send_frame(g_ptrs[i].ptr);
        g_ptrs[i].focus = NULL;
    }
    /* Nobody owns the pointer image now: the app's arrow, not the image of the window the pointer left
     * (the resize arrow of a window's bottom border stayed over the empty desktop and the taskbar). */
    g_cursor_surface = NULL;
    cursor_publish_default();
}

static void drag_begin(struct surface *s, int resizing, uint32_t edges) {
    /* Only for the window the button went down on, and not under a lock or confine. */
    if (g_desktop || g_active_constraint || g_drag.s || !g_grab || g_grab != s || !s->mapped ||
        s->role != ROLE_TOPLEVEL || s->fullscreen || surface_is_taskbar(s))
        return;
    surface_size(s, &g_drag.w, &g_drag.h);
    g_drag.s = s;
    g_drag.resizing = resizing;
    g_drag.edges = edges;
    g_drag.px = g_ptr_x;
    g_drag.py = g_ptr_y;
    g_drag.x = s->placed ? s->x : 0;
    g_drag.y = s->placed ? s->y : 0;
    g_drag.cw = g_drag.w;
    g_drag.ch = g_drag.h;
    s->x = g_drag.x;
    s->y = g_drag.y;
    s->placed = 1;
    s->auto_pos = 0; /* the user is placing it now: layout_toplevels leaves it where the drag puts it */
    raise_toplevel(s, 0);
    pointer_unfocus();
}

static void drag_update(void) {
    struct surface *s = g_drag.s;
    int W, H;
    double dx = g_ptr_x - g_drag.px, dy = g_ptr_y - g_drag.py;
    scene_size(&W, &H);
    if (!g_drag.resizing) {
        const int keep = 48;               /* the title bar stays reachable */
        int nx = g_drag.x + (int)dx, ny = g_drag.y + (int)dy;
        if (g_output_w > 0 && wine_shell_connected()) {
            /* Wine's screen is the size Winlator set: a window stays inside it (above the taskbar), it can't
             * be dragged out of the picture where Wine can't reach it. A window larger than the screen can
             * still slide until its far edge lines up. */
            int WH = H - taskbar_height();
            int minx = g_drag.w < W ? 0 : W - g_drag.w, maxx = g_drag.w < W ? W - g_drag.w : 0;
            int miny = g_drag.h < WH ? 0 : WH - g_drag.h, maxy = g_drag.h < WH ? WH - g_drag.h : 0;
            if (nx > maxx) nx = maxx;
            if (nx < minx) nx = minx;
            if (ny > maxy) ny = maxy;
            if (ny < miny) ny = miny;
        } else {
            if (nx > W - keep) nx = W - keep;
            if (nx < keep - g_drag.w) nx = keep - g_drag.w;
            if (ny > H - keep) ny = H - keep;
            if (ny < 0) ny = 0;
        }
        if (nx != s->x || ny != s->y) {
            s->x = nx;
            s->y = ny;
            schedule_render();
        }
        return;
    }
    int nw = g_drag.w, nh = g_drag.h;
    if (g_drag.edges & 8) nw += (int)dx;
    if (g_drag.edges & 4) nw -= (int)dx;
    if (g_drag.edges & 2) nh += (int)dy;
    if (g_drag.edges & 1) nh -= (int)dy;
    int minw = s->min_w > 64 ? s->min_w : 64, minh = s->min_h > 32 ? s->min_h : 32;
    if (nw < minw) nw = minw;
    if (nh < minh) nh = minh;
    if (s->max_w > 0 && nw > s->max_w) nw = s->max_w;
    if (s->max_h > 0 && nh > s->max_h) nh = s->max_h;
    if (g_output_w > 0 && wine_shell_connected()) {
        /* Keep the dragged edge inside Wine's screen too (never below the minimum size). */
        int WH = H - taskbar_height(), lim;
        if (g_drag.edges & 8) { lim = W - g_drag.x;  if (nw > lim && lim >= minw) nw = lim; }
        if (g_drag.edges & 4) { lim = g_drag.x + g_drag.w; if (nw > lim && lim >= minw) nw = lim; }
        if (g_drag.edges & 2) { lim = WH - g_drag.y; if (nh > lim && lim >= minh) nh = lim; }
        if (g_drag.edges & 1) { lim = g_drag.y + g_drag.h; if (nh > lim && lim >= minh) nh = lim; }
    }
    /* The edge opposite the one dragged stays where it was. */
    s->x = g_drag.x + ((g_drag.edges & 4) ? g_drag.w - nw : 0);
    s->y = g_drag.y + ((g_drag.edges & 1) ? g_drag.h - nh : 0);
    if (nw != g_drag.cw || nh != g_drag.ch) {
        g_drag.cw = nw;
        g_drag.ch = nh;
        if (s->xdg_toplevel && s->xdg_surface) send_toplevel_configure_sized(s, nw, nh, 1);
    }
    schedule_render();
}

/* The button was let go: the final size (no longer resizing), then the pointer goes back to the
 * window with the release the client never saw. */
static void drag_end(uint32_t button) {
    struct surface *s = g_drag.s;
    g_drag.s = NULL;
    g_grab = NULL;
    if (!s) return;
    if (g_drag.resizing && s->xdg_toplevel && s->xdg_surface)
        send_toplevel_configure_sized(s, g_drag.cw, g_drag.ch, 0);
    struct wl_client *client = wl_resource_get_client(s->resource);
    struct seat_pointer *sp;
    if (!pointer_for(client)) return;
    int tx = s->placed ? s->x : 0, ty = s->placed ? s->y : 0;
    pointer_focus(s->resource, wl_fixed_from_double(g_ptr_x - tx), wl_fixed_from_double(g_ptr_y - ty));
    uint32_t t = now_ms();
    for_each_pointer_of(client, sp) {
        wl_pointer_send_button(sp->ptr, wl_display_next_serial(g_display), t, button ? button : BTN_LEFT,
                               WL_POINTER_BUTTON_STATE_RELEASED);
        if (wl_resource_get_version(sp->ptr) >= WL_POINTER_FRAME_SINCE_VERSION)
            wl_pointer_send_frame(sp->ptr);
    }
}

static void drag_cancel_surface(struct surface *s) {
    if (g_drag.s == s) g_drag.s = NULL;
}

/* ------------------------------------------------------------------ pointer events */

/* One pointer event: a motion, then an optional button change (button 0 = none). Absolute
 * x,y are scene coordinates; with `relative` they are a delta. While a lock holds the pointer
 * stays put and the delta (or the change between absolute positions) becomes relative motion
 * for the locking program; a confine keeps the pointer inside its area. */
static void pointer_input(double x, double y, int relative, uint32_t button, int pressed) {
    struct surface *target;
    struct constraint *k = g_active_constraint;
    double dx, dy;

    if (relative) {
        dx = x; dy = y;
    } else {
        dx = g_raw_valid ? x - g_raw_x : 0;
        dy = g_raw_valid ? y - g_raw_y : 0;
        g_raw_x = x; g_raw_y = y; g_raw_valid = 1;
    }

    if (k && k->is_lock) {
        target = k->surface;
    } else {
        if (relative) {
            int w, h;
            scene_size(&w, &h);
            x = g_ptr_x + dx; y = g_ptr_y + dy;
            if (x < 0) x = 0;
            if (y < 0) y = 0;
            if (x > w - 1) x = w - 1;
            if (y > h - 1) y = h - 1;
        }
        if (k) confine_clamp(k, &x, &y);
        g_ptr_x = x; g_ptr_y = y;
        if (k) {
            target = k->surface;
        } else if (g_desktop) {
            target = g_desktop;
        } else if (g_drag.s) {
            /* The compositor runs a window move / resize: the client sees nothing until it ends. */
            if (button && !pressed) drag_end(button);
            else if (!button) drag_update();
            wl_display_flush_clients(g_display);
            return;
        } else {
            target = g_grab ? g_grab : surface_at(x, y);
            if (button && !pressed && g_swallow_release) {
                /* the release of a press that only dismissed a popup */
                g_swallow_release = 0;
                g_grab = NULL;
                return;
            }
            if (button && pressed) g_swallow_release = 0;
            if (button && pressed && popups_dismiss(target)) {
                g_swallow_release = 1;
                return;
            }
            if (button && pressed) {
                if (!g_desktop && target) {
                    char name[160];
                    int tw, th;
                    describe(target, name, sizeof(name));
                    surface_size(target, &tw, &th);
                    droiddeck_log("input", "press at scene %d,%d went to %s (%dx%d at %d,%d)", (int)x, (int)y, name, tw, th,
                               target->placed ? target->x : 0, target->placed ? target->y : 0);
                }
                /* A press brings the window under it to the front, with its dialogs. */
                if (target && target->role == ROLE_TOPLEVEL) raise_toplevel(target, 0);
                g_grab = target;
                /* a layer surface that asked for no keyboard (a panel, a notification) must not take the keys */
                if (target && target->xdg_popup) {
                    /* a click in a menu leaves the keys with the window it belongs to */
                } else if (!target || target->role != ROLE_LAYER ||
                    target->layer_cur.kbd != ZWLR_LAYER_SURFACE_V1_KEYBOARD_INTERACTIVITY_NONE)
                    g_key_target = target;
            }
            if (button && !pressed) g_grab = NULL;
        }
    }
    if (!target) {
        /* Over empty desktop (no window there, no Wine desktop surface): the window the pointer came from must
         * be told it left, or it keeps the pointer and its cursor image (a resize arrow) indefinitely. */
        if (!g_desktop && !k) { pointer_unfocus(); wl_display_flush_clients(g_display); }
        return;
    }

    struct wl_client *client = wl_resource_get_client(target->resource);
    struct seat_pointer *sp;
    if (!pointer_for(client)) return;
    int tx = 0, ty = 0;
    if (target != g_desktop && target->placed) { tx = target->x; ty = target->y; }
    wl_fixed_t fx = wl_fixed_from_double(g_ptr_x - tx), fy = wl_fixed_from_double(g_ptr_y - ty);
    uint32_t t = now_ms();

    pointer_focus(target->resource, fx, fy);
    if (!(k && k->is_lock))
        for_each_pointer_of(client, sp) wl_pointer_send_motion(sp->ptr, t, fx, fy);
    send_relative_motion(client, dx, dy);
    for_each_pointer_of(client, sp) {
        if (button)
            wl_pointer_send_button(sp->ptr, wl_display_next_serial(g_display), t, button,
                                   pressed ? WL_POINTER_BUTTON_STATE_PRESSED : WL_POINTER_BUTTON_STATE_RELEASED);
        if (wl_resource_get_version(sp->ptr) >= WL_POINTER_FRAME_SINCE_VERSION)
            wl_pointer_send_frame(sp->ptr);
    }
    /* A click lands text input (the soft keyboard's IME text) on the window under the pointer:
     * that's where Wine's focus goes, and winewayland routes IME updates per process. */
    if (button && pressed && !(k && k->is_lock)) {
        struct surface *clicked = toplevel_at(g_ptr_x, g_ptr_y);
        if (clicked) g_ime_click = clicked;
        droiddeck_text_input_refocus();
    }
    wl_display_flush_clients(g_display);
}

/* Absolute motion to scene x,y, then an optional button change. */
static void pointer_event(double x, double y, uint32_t button, int pressed) {
    pointer_input(x, y, 0, button, pressed);
}

/* A delta from the app's relative input path (Relative Mouse, captured mouse, stick-as-mouse). */
static void pointer_delta(double dx, double dy) {
    pointer_input(dx, dy, 1, 0, 0);
}

/* A button change at the current pointer position. */
static void pointer_button(uint32_t button, int pressed) {
    /* A press, or the end of a window drag the compositor itself runs, takes the normal path. */
    if (pressed || g_drag.s) {
        pointer_input(0, 0, 1, button, pressed);
        return;
    }
    if (g_swallow_release) { g_swallow_release = 0; g_grab = NULL; return; }
    /* Releases also clean up interrupted gestures: deliver them to the existing pointer focus without
     * motion or hit-testing (native touch has its own coordinates, replaying g_ptr_x/y could warp the
     * game's cursor). */
    uint32_t t = now_ms();
    for (int i = 0; i < g_nptrs; i++) {
        struct seat_pointer *sp = &g_ptrs[i];
        if (!sp->focus) continue;
        wl_pointer_send_button(sp->ptr, wl_display_next_serial(g_display), t, button,
                               WL_POINTER_BUTTON_STATE_RELEASED);
        if (wl_resource_get_version(sp->ptr) >= WL_POINTER_FRAME_SINCE_VERSION)
            wl_pointer_send_frame(sp->ptr);
    }
    g_grab = NULL;
    wl_display_flush_clients(g_display);
}

/* The size of the scene the compositor last drew (what the screen shows, letterboxed): out = [w, h].
 * Without a Wine desktop it follows the largest window, so it is NOT always the session size the app
 * asked for - a Qt dialog taller than its main window grows it. The app's touch mapping and cursor
 * overlay must use this size, or a tap lands where the cursor is not (the dialog's OK button could not
 * be hit). Returns the ints written, 0 when out is too small or nothing was drawn yet. */
int droiddeck_scene_size(int *out, int cap) {
    int w = __atomic_load_n(&g_scene_pub_w, __ATOMIC_RELAXED);
    int h = __atomic_load_n(&g_scene_pub_h, __ATOMIC_RELAXED);
    if (!out || cap < 2 || w <= 0 || h <= 0) return 0;
    out[0] = w;
    out[1] = h;
    return 2;
}

/* The pointer's scene position for the app's cursor overlay, in 1/16 pixel: out[0]=x, out[1]=y.
 * Called from the UI thread; g_ptr_x/y are written on the compositor thread, so they are read with
 * atomic loads (an aligned 64-bit load is never torn on arm64). Returns the ints written. */
int droiddeck_cursor_position(int *out, int cap) {
    double x, y;
    if (!out || cap < 2) return 0;
    __atomic_load(&g_ptr_x, &x, __ATOMIC_RELAXED);
    __atomic_load(&g_ptr_y, &y, __ATOMIC_RELAXED);
    out[0] = (int)(x * 16.0);
    out[1] = (int)(y * 16.0);
    return 2;
}

/* Java touch events arrive in INPUT_SPACE over the whole output: action 0=press, 1=move, 2=release.
 * Output pixels go through the inverse of the scale mode's mapping (letterbox bars, FILL crop, a
 * TOP/BOTTOM half), so the touch lands on the scene pixel that is drawn under the finger. */
static void deliver_pointer(const struct input_msg *m) {
    int w, h, ow, oh;
    double x, y;
    scene_size(&w, &h);
    vkp_output_size(&ow, &oh);
    if (ow <= 0 || oh <= 0 ||
        !vkp_output_to_scene((double)m->p2 * ow / INPUT_SPACE_W, (double)m->p3 * oh / INPUT_SPACE_H, &x, &y)) {
        x = (double)m->p2 * w / INPUT_SPACE_W; /* nothing drawn yet: plain stretch */
        y = (double)m->p3 * h / INPUT_SPACE_H;
    }
    if (x < 0) x = 0;
    if (y < 0) y = 0;
    if (x > w - 1) x = w - 1;
    if (y > h - 1) y = h - 1;
    pointer_event(x, y, m->p1 == 1 ? 0 : BTN_LEFT, m->p1 == 0);
}

static void input_output_to_scene(int px, int py, double *x, double *y) {
    int w, h, ow, oh;
    scene_size(&w, &h);
    vkp_output_size(&ow, &oh);
    if (ow <= 0 || oh <= 0 ||
        !vkp_output_to_scene((double)px * ow / INPUT_SPACE_W, (double)py * oh / INPUT_SPACE_H, x, y)) {
        *x = (double)px * w / INPUT_SPACE_W;
        *y = (double)py * h / INPUT_SPACE_H;
    }
    if (*x < 0) *x = 0;
    if (*y < 0) *y = 0;
    if (*x > w - 1) *x = w - 1;
    if (*y > h - 1) *y = h - 1;
}

static int touch_points_for_client(struct wl_client *client) {
    for (int i = 0; i < MAX_TOUCH_POINTS; i++) {
        struct surface *surface = g_touch_points[i].surface;
        if (surface && wl_resource_get_client(surface->resource) == client) return 1;
    }
    return 0;
}

static void touch_frame(struct wl_client *client) {
    struct seat_touch *st;
    for_each_touch_of(client, st)
        if (wl_resource_get_version(st->touch) >= WL_TOUCH_FRAME_SINCE_VERSION)
            wl_touch_send_frame(st->touch);
}

static void touch_cancel_client(struct wl_client *client) {
    struct seat_touch *st;
    int release_pointer = 0;
    for_each_touch_of(client, st) {
        if (st->focus) wl_touch_send_cancel(st->touch);
        st->focus = NULL;
    }
    for (int i = 0; i < MAX_TOUCH_POINTS; i++) {
        struct surface *surface = g_touch_points[i].surface;
        if (surface && wl_resource_get_client(surface->resource) == client) {
            release_pointer |= g_touch_points[i].pointer_fallback;
            memset(&g_touch_points[i], 0, sizeof(g_touch_points[i]));
        }
    }
    if (release_pointer) pointer_button(BTN_LEFT, 0);
    wl_display_flush_clients(g_display);
}

static void touch_cancel_all(void) {
    int release_pointer = 0;
    for (int i = 0; i < g_ntouches; i++) {
        if (g_touches[i].focus) wl_touch_send_cancel(g_touches[i].touch);
        g_touches[i].focus = NULL;
    }
    for (int i = 0; i < MAX_TOUCH_POINTS; i++)
        release_pointer |= g_touch_points[i].pointer_fallback;
    memset(g_touch_points, 0, sizeof(g_touch_points));
    if (release_pointer) pointer_button(BTN_LEFT, 0);
    wl_display_flush_clients(g_display);
}

static void touch_cancel_surface(struct surface *surface) {
    struct wl_client *client = wl_resource_get_client(surface->resource);
    for (int i = 0; i < MAX_TOUCH_POINTS; i++)
        if (g_touch_points[i].surface == surface) {
            touch_cancel_client(client);
            return;
        }
}

static struct surface *touch_target_at(double x, double y) {
    struct surface *target = surface_at(x, y);
    if (target) return target;
    if (g_desktop) return g_desktop;
    return g_grab ? g_grab : g_key_target;
}

static void touch_down(int id, double x, double y) {
    if (id < 0 || id >= MAX_TOUCH_POINTS) return;
    struct surface *target = touch_target_at(x, y);
    if (!target) return;
    if (!g_desktop && target->role == ROLE_TOPLEVEL) raise_toplevel(target, 0);
    struct wl_client *client = wl_resource_get_client(target->resource);
    /* A down on an id that is still held means that sequence's up was lost: end it first. The
     * fingers still down are counted only after that - counted before, a lost up left any_active
     * set, and on the pointer path every later touch was dropped (a tap or swipe did nothing). */
    if (g_touch_points[id].surface) touch_cancel_client(client);
    int any_active = 0;
    for (int i = 0; i < MAX_TOUCH_POINTS; i++) {
        struct surface *active = g_touch_points[i].surface;
        if (!active) continue;
        if (active != target) {
            touch_cancel_all();
            any_active = 0;
            break;
        }
        any_active = 1;
    }
    struct seat_touch *st;
    int has_touch = 0;
    for_each_touch_of(client, st) has_touch = 1;
    /* One line per gesture (first finger), so a test can see where a touch went. */
    if (!any_active) {
        char name[160];
        describe(target, name, sizeof(name));
        droiddeck_log("touch", "%s gets %s", name, has_touch ? "touch" : "the pointer (it takes no touch)");
    }
    if (!has_touch) {
        if (any_active) return;  /* one finger drives the pointer; a second one is ignored */
        g_touch_points[id].surface = target;
        g_touch_points[id].pointer_fallback = 1;
        pointer_event(x, y, BTN_LEFT, 1);
        wl_display_flush_clients(g_display);
        return;
    }
    int tx = 0, ty = 0;
    if (target != g_desktop && target->placed) { tx = target->x; ty = target->y; }
    wl_fixed_t fx = wl_fixed_from_double(x - tx), fy = wl_fixed_from_double(y - ty);
    int sent = 0;
    for_each_touch_of(client, st) {
        st->focus = target->resource;
        wl_touch_send_down(st->touch, wl_display_next_serial(g_display), now_ms(),
                           target->resource, id, fx, fy);
        sent = 1;
    }
    if (!sent) return;
    g_touch_points[id].surface = target;
    touch_frame(client);
    wl_display_flush_clients(g_display);
}

static void touch_motion(int id, double x, double y) {
    if (id < 0 || id >= MAX_TOUCH_POINTS) return;
    struct surface *target = g_touch_points[id].surface;
    if (!target) return;
    if (g_touch_points[id].pointer_fallback) {
        pointer_event(x, y, 0, 0);
        wl_display_flush_clients(g_display);
        return;
    }
    struct wl_client *client = wl_resource_get_client(target->resource);
    int tx = 0, ty = 0;
    if (target != g_desktop && target->placed) { tx = target->x; ty = target->y; }
    wl_fixed_t fx = wl_fixed_from_double(x - tx), fy = wl_fixed_from_double(y - ty);
    struct seat_touch *st;
    for_each_touch_of(client, st)
        if (st->focus == target->resource)
            wl_touch_send_motion(st->touch, now_ms(), id, fx, fy);
    touch_frame(client);
    wl_display_flush_clients(g_display);
}

static void touch_up(int id, double x, double y) {
    if (id < 0 || id >= MAX_TOUCH_POINTS) return;
    struct surface *target = g_touch_points[id].surface;
    if (!target) return;
    if (g_touch_points[id].pointer_fallback) {
        memset(&g_touch_points[id], 0, sizeof(g_touch_points[id]));
        pointer_event(x, y, BTN_LEFT, 0);
        wl_display_flush_clients(g_display);
        return;
    }
    struct wl_client *client = wl_resource_get_client(target->resource);
    struct seat_touch *st;
    for_each_touch_of(client, st)
        if (st->focus == target->resource)
            wl_touch_send_up(st->touch, wl_display_next_serial(g_display), now_ms(), id);
    memset(&g_touch_points[id], 0, sizeof(g_touch_points[id]));
    touch_frame(client);
    if (!touch_points_for_client(client))
        for_each_touch_of(client, st) st->focus = NULL;
    wl_display_flush_clients(g_display);
}

static void deliver_touch(const struct input_msg *m) {
    double x, y;
    input_output_to_scene(m->p3, m->p4, &x, &y);
    if (m->p1 == 0) touch_down(m->p2, x, y);
    else if (m->p1 == 1) touch_motion(m->p2, x, y);
    else if (m->p1 == 2) touch_up(m->p2, x, y);
    else if (m->p1 == 3) touch_cancel_all();
}

static void key_event(uint32_t evdev, int pressed);
struct wl_resource *droiddeck_ime_target(void);
static void deliver_key(const struct input_msg *m) {
    key_event((uint32_t)m->p1, m->p2);
}

/* Vertical wheel steps (negative = up) at the current pointer position. */
static void scroll_event(int steps) {
    struct surface *target = g_active_constraint ? g_active_constraint->surface
                           : g_desktop ? g_desktop : (g_grab ? g_grab : toplevel_at(g_ptr_x, g_ptr_y));
    if (!target || !steps) return;
    struct wl_client *client = wl_resource_get_client(target->resource);
    struct seat_pointer *sp;
    if (!pointer_for(client)) return;
    int tx = 0, ty = 0;
    if (target != g_desktop && target->placed) { tx = target->x; ty = target->y; }
    uint32_t t = now_ms();
    pointer_focus(target->resource, wl_fixed_from_double(g_ptr_x - tx), wl_fixed_from_double(g_ptr_y - ty));
    for_each_pointer_of(client, sp) {
        /* From version 8 the discrete event is replaced by value120 and must not be sent. */
        if (wl_resource_get_version(sp->ptr) >= WL_POINTER_AXIS_VALUE120_SINCE_VERSION)
            wl_pointer_send_axis_value120(sp->ptr, WL_POINTER_AXIS_VERTICAL_SCROLL, steps * 120);
        else if (wl_resource_get_version(sp->ptr) >= WL_POINTER_AXIS_DISCRETE_SINCE_VERSION)
            wl_pointer_send_axis_discrete(sp->ptr, WL_POINTER_AXIS_VERTICAL_SCROLL, steps);
        wl_pointer_send_axis(sp->ptr, t, WL_POINTER_AXIS_VERTICAL_SCROLL, wl_fixed_from_int(steps * 10));
        if (wl_resource_get_version(sp->ptr) >= WL_POINTER_FRAME_SINCE_VERSION)
            wl_pointer_send_frame(sp->ptr);
    }
    wl_display_flush_clients(g_display);
}

/* Smooth wheel motion on one axis (0 = vertical, 1 = horizontal) in 1/120 notch, positive = down or
 * right. The touchpad scrolls a few pixels at a time instead of a whole notch per 40 px of finger. A
 * client that binds wl_pointer 8 or later takes value120 as it is; older ones get whole notches
 * from a remainder kept here. */
static int g_scroll_rem[2];
static void scroll_smooth(int axis, int v120) {
    struct surface *target = g_active_constraint ? g_active_constraint->surface
                           : g_desktop ? g_desktop : (g_grab ? g_grab : toplevel_at(g_ptr_x, g_ptr_y));
    if (!target || !v120 || axis < 0 || axis > 1) return;
    struct wl_client *client = wl_resource_get_client(target->resource);
    struct seat_pointer *sp;
    if (!pointer_for(client)) return;
    int tx = 0, ty = 0;
    if (target != g_desktop && target->placed) { tx = target->x; ty = target->y; }
    uint32_t t = now_ms();
    uint32_t wl_axis = axis ? WL_POINTER_AXIS_HORIZONTAL_SCROLL : WL_POINTER_AXIS_VERTICAL_SCROLL;
    int notches;
    g_scroll_rem[axis] += v120;
    notches = g_scroll_rem[axis] / 120;
    g_scroll_rem[axis] -= notches * 120;
    pointer_focus(target->resource, wl_fixed_from_double(g_ptr_x - tx), wl_fixed_from_double(g_ptr_y - ty));
    for_each_pointer_of(client, sp) {
        int ver = wl_resource_get_version(sp->ptr);
        if (ver >= WL_POINTER_AXIS_VALUE120_SINCE_VERSION)
            wl_pointer_send_axis_value120(sp->ptr, wl_axis, v120);
        else if (ver >= WL_POINTER_AXIS_DISCRETE_SINCE_VERSION && notches)
            wl_pointer_send_axis_discrete(sp->ptr, wl_axis, notches);
        wl_pointer_send_axis(sp->ptr, t, wl_axis, wl_fixed_from_double(v120 * 10.0 / 120.0));
        if (ver >= WL_POINTER_FRAME_SINCE_VERSION) wl_pointer_send_frame(sp->ptr);
    }
    wl_display_flush_clients(g_display);
}

/* Folds a key into the modifier state; returns whether the state changed. */
static int update_modifiers(uint32_t evdev, int pressed) {
    static const struct { uint32_t evdev, mask; } mod_keys[] = {
        { 42, 0x1 }, { 54, 0x1 },     /* Shift L/R */
        { 29, 0x4 }, { 97, 0x4 },     /* Control L/R */
        { 56, 0x8 }, { 100, 0x8 },    /* Alt L/R, both Mod1 in this keymap */
        { 125, 0x40 }, { 126, 0x40 }, /* Super L/R */
    };
    uint32_t depressed = g_mods_depressed, locked = g_mods_locked;
    if (evdev == 58) { /* Caps Lock toggles on press */
        if (pressed) locked ^= 0x2;
    } else {
        int i, n = (int)(sizeof(mod_keys) / sizeof(mod_keys[0]));
        for (i = 0; i < n && mod_keys[i].evdev != evdev; i++) {}
        if (i == n) return 0;
        if (pressed) g_mod_keys_held |= 1u << i; else g_mod_keys_held &= ~(1u << i);
        depressed = 0;
        for (int j = 0; j < n; j++) if (g_mod_keys_held & (1u << j)) depressed |= mod_keys[j].mask;
    }
    if (depressed == g_mods_depressed && locked == g_mods_locked) return 0;
    g_mods_depressed = depressed;
    g_mods_locked = locked;
    return 1;
}

static void key_event(uint32_t evdev, int pressed) {
    if (evdev < 0x300) {
        uint8_t bit = (uint8_t)(1u << (evdev & 7));
        if (pressed && (g_keys_down[evdev >> 3] & bit)) return;
        if (pressed) g_keys_down[evdev >> 3] |= bit; else g_keys_down[evdev >> 3] &= (uint8_t)~bit;
    }
    /* Tracked even with nothing to deliver to, so a Shift released unseen is not left held. */
    int mods_changed = update_modifiers(evdev, pressed);
    /* Keys go to the program window the user last clicked (else the topmost non-shell window),
     * never to Wine's desktop surface: winewayland hands each key to the hwnd of the surface that
     * holds keyboard focus, and a key handed to explorer's desktop hwnd is queued to explorer's
     * thread, not to the foreground program (X11 delivers keys to the focused app window, so
     * this mirrors it). The desktop itself is the last resort. */
    struct surface *target = layer_exclusive_focus(); /* a lock screen or launcher holding the keyboard */
    struct wl_resource *ime = target ? NULL : droiddeck_ime_target();
    if (ime) target = wl_resource_get_user_data(ime);
    if (!target && g_key_target && (g_key_target->mapped || g_key_target->layer_mapped) &&
        g_key_target != g_desktop)
        target = g_key_target;
    if (!target) target = g_desktop;
    if (!target) {
        struct surface *s;
        wl_list_for_each_reverse(s, &g_toplevels, toplevel_link) { target = s; break; }
    }
    if (!target) return;
    struct wl_client *client = wl_resource_get_client(target->resource);
    struct seat_keyboard *sk;
    if (!keyboard_for(client)) return;
    keyboard_focus(target->resource);
    for_each_keyboard_of(client, sk) {
        wl_keyboard_send_key(sk->kb, wl_display_next_serial(g_display), now_ms(), evdev,
                             pressed ? WL_KEYBOARD_KEY_STATE_PRESSED : WL_KEYBOARD_KEY_STATE_RELEASED);
        if (mods_changed)
            wl_keyboard_send_modifiers(sk->kb, wl_display_next_serial(g_display),
                                       g_mods_depressed, 0, g_mods_locked, 0);
    }
    wl_display_flush_clients(g_display);
}

/* The output changed size under a running session (a foldable opened or closed, with the
 * session following the screen). Every client that has had its first configure is told the new
 * size: gamescope's Wayland backend and the desktop's KWin both resize their output to it, and
 * the next buffers they commit fill the new panel instead of being letterboxed onto it. */
static void output_resized(void) {
    struct surface *s;
    struct wl_resource *r;
    xdg_output_resized();  /* zxdg_output_v1: the new logical size, committed by wl_output.done below */
    wl_resource_for_each(r, &g_outputs) {
        output_send_mode(r);
        if (wl_resource_get_version(r) >= 2) wl_output_send_done(r);
    }
    wl_list_for_each(s, &g_surfaces, link)
        if (s->xdg_toplevel && s->toplevel_committed) send_toplevel_configure(s);
    wl_list_for_each(s, &g_surfaces, link)
        if (s->layer_res && s->layer_configured) layer_send_configure(s);
    droiddeck_log("display", "output resized to %dx%d", g_output_w, g_output_h);
    wl_display_flush_clients(g_display);
}

/* Ask every program window to close itself (xdg_toplevel.close), like pressing the X in a title bar.
 * Qt/GTK/SDL programs then run their normal quit path and write their settings. Xwayland's own toplevel
 * is skipped: closing the rootful X server would end every X11 program before it could save anything
 * (those are closed from the guest side with WM_DELETE_WINDOW). Popups, the desktop and layer surfaces
 * are not toplevels and are left alone. */
static volatile int g_close_count;
static void close_all_toplevels(void) {
    struct surface *s;
    int n = 0;
    wl_list_for_each(s, &g_surfaces, link) {
        if (!s->xdg_toplevel || s->role != ROLE_TOPLEVEL) continue;
        const char *prog = client_name(wl_resource_get_client(s->resource));
        if (prog && strstr(prog, "Xwayland")) continue;
        xdg_toplevel_send_close(s->xdg_toplevel);
        n++;
    }
    g_close_count = n;
    droiddeck_log("display", "close requested for %d toplevel window(s)", n);
    wl_display_flush_clients(g_display);
}

/* wl event-loop callback: drain queued input events written by the Android UI thread. */
static int on_input_readable(int fd, uint32_t mask, void *data) {
    struct input_msg m;
    /* Choreographer ticks are coalesced: after a stall (a swapchain rebuild, a slow present) the pipe holds
     * a tick for every refresh that went by, and handling each one drew the scene again and again in a
     * burst. Only the newest matters; it is handled once, after the input that arrived with it. */
    int have_tick = 0;
    int64_t last_tick = 0;
    while (read(fd, &m, sizeof(m)) == (ssize_t)sizeof(m)) {
        switch (m.type) {
        case 1: deliver_key(&m); break;
        case 2: pointer_event(m.p1, m.p2, 0, 0); break;          /* scene motion */
        case 3: pointer_button(m.p1, m.p2); break;               /* button at pointer */
        case 4: scroll_event(m.p1); break;
        case 9: scroll_smooth(m.p1, m.p2); break;                /* smooth wheel: axis, 1/120 notch */
        case 5: last_tick = ((int64_t)m.p1 << 32) | (uint32_t)m.p2; have_tick = 1; break;
        case 6: pointer_delta(m.p1 / 256.0, m.p2 / 256.0); break; /* relative motion, 1/256 px */
        case 7: deliver_touch(&m); break;
        case 8: output_resized(); break;
        case 10: close_all_toplevels(); break;                   /* graceful close of program windows */
        default: deliver_pointer(&m); break;
        }
    }
    if (have_tick) on_vsync(last_tick);
    return 0;
}

/* Called from JNI (Android UI thread). Queues a pointer event; the compositor thread
 * dispatches it. x/y are in INPUT_SPACE (0..1919, 0..1079) over the whole output. */
void droiddeck_wayland_send_pointer(int action, int x, int y) {
    if (g_input_pipe[1] < 0) return;
    struct input_msg m = { 0, action, x, y, 0 };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

void droiddeck_wayland_send_touch(int action, int pointer_id, int x, int y) {
    if (g_input_pipe[1] < 0) return;
    struct input_msg m = { 7, action, pointer_id, x, y };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

/* Called from JNI. Queues a key event. evdev = Linux input keycode (e.g. KEY_A=30); state 1=down 0=up. */
void droiddeck_wayland_send_key(int evdev, int state) {
    if (g_input_pipe[1] < 0) return;
    struct input_msg m = { 1, evdev, state, 0, 0 };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

/* Called from JNI after g_output_w/h changed: the compositor thread re-sends the size. */
void droiddeck_wayland_output_resized(void) {
    if (g_input_pipe[1] < 0) return;
    struct input_msg m = { 8, 0, 0, 0, 0 };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

/* Called from JNI (any thread): queue a close request for every program window; the compositor thread
 * sends it. droiddeck_wayland_close_count() is how many windows the last request reached. */
void droiddeck_wayland_close_toplevels(void) {
    if (g_input_pipe[1] < 0) { g_close_count = 0; return; }
    g_close_count = 0;
    struct input_msg m = { 10, 0, 0, 0, 0 };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

int droiddeck_wayland_close_count(void) { return g_close_count; }

/* Called from JNI on every screen refresh (Choreographer). */
void droiddeck_wayland_vsync(int64_t frame_time_ns) {
    if (g_input_pipe[1] < 0) return;
    struct input_msg m = { 5, (int)(frame_time_ns >> 32), (int)(uint32_t)frame_time_ns, 0, 0 };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

/* Called from JNI with the app's X-server input (on-screen controls, mouse): type 2 = motion
 * to scene x,y; 3 = evdev button a pressed/released (b); 4 = a wheel steps (negative = up);
 * 6 = relative motion by a,b in 1/256 pixel (the app's Relative Mouse / captured-mouse path);
 * 9 = smooth wheel on axis a (0 vertical, 1 horizontal) by b/120 of a notch (the touchpad's scroll). */
void droiddeck_wayland_send_scene_input(int type, int a, int b) {
    if (g_input_pipe[1] < 0) return;
    struct input_msg m = { type, a, b, 0, 0 };
    ssize_t n = write(g_input_pipe[1], &m, sizeof(m));
    (void)n;
}

/* ------------------------------------------------------------------ extension module hooks
 * What wl_clipboard.c / wl_text_input.c need from the scene (see droiddeck_ext.h). */

const char *droiddeck_client_name(struct wl_client *client) { return client_name(client); }
struct wl_display *droiddeck_get_display(void) { return g_display; }
void droiddeck_request_redraw(void) { schedule_render(); }

/* The surface text input follows: the last clicked mapped program window, else the topmost
 * mapped window not owned by the desktop's process (explorer). NULL when there is none. */
struct wl_resource *droiddeck_ime_target(void) {
    struct surface *s;
    if (g_ime_click && g_ime_click->mapped) return g_ime_click->resource;
    struct wl_client *shell = g_desktop ? wl_resource_get_client(g_desktop->resource) : NULL;
    wl_list_for_each_reverse(s, &g_toplevels, toplevel_link)
        if (!shell || wl_resource_get_client(s->resource) != shell) return s->resource;
    return NULL;
}

void droiddeck_surface_scene_origin(struct wl_resource *surface, int *x, int *y) {
    struct surface *s = surface ? wl_resource_get_user_data(surface) : NULL;
    *x = 0; *y = 0;
    if (s && s->placed) { *x = s->x; *y = s->y; }
}

void droiddeck_inject_key(uint32_t evdev, int pressed) { key_event(evdev, pressed); }

/* ------------------------------------------------------------------ 10 s summary */

static struct wl_event_source *g_stats_timer;
/* The last window's zero-copy count, kept for the app (WaylandCompositor.nativeZeroCopyFrames). */
volatile unsigned g_zero_copy_last;

/* One line a minute for a desktop left running for hours: open file descriptors, resident memory and the
 * object counts that would grow if something leaked (surfaces, queued buffer releases, swapchains built).
 * A number that climbs between lines is the leak. */
static void log_health(void) {
    int fds = 0, surfaces = 0, releases = 0;
    long rss_pages = 0, total_pages = 0;
    DIR *d = opendir("/proc/self/fd");
    if (d) {
        while (readdir(d)) fds++;
        closedir(d);
        fds -= 3; /* ".", ".." and the descriptor opendir itself holds */
    }
    FILE *f = fopen("/proc/self/statm", "r");
    if (f) {
        if (fscanf(f, "%ld %ld", &total_pages, &rss_pages) != 2) rss_pages = 0;
        fclose(f);
    }
    struct surface *s;
    struct pending_release *pr;
    wl_list_for_each(s, &g_surfaces, link) surfaces++;
    wl_list_for_each(pr, &g_pending_releases, link) releases++;
    char vkmem[96];
    if (vkmb_limit_mb() > 0)
        snprintf(vkmem, sizeof(vkmem), "%.0f of %d MB", (double)vkmb_used_bytes() / 1048576.0, vkmb_limit_mb());
    else
        snprintf(vkmem, sizeof(vkmem), "%.0f MB, no limit", (double)vkmb_used_bytes() / 1048576.0);
    droiddeck_log("health", "%d open fds | %.0f MB resident | %s Vulkan | %u refused | %d surfaces | %d buffer releases queued | %u swapchains built",
               fds, (double)rss_pages * (double)sysconf(_SC_PAGESIZE) / 1048576.0, vkmem, vkmb_refused(), surfaces, releases,
               vkp_swapchain_builds());
}

static int on_stats_timer(void *data) {
    int windows = 0;
    struct surface *s;
    static unsigned health_tick;
    if (++health_tick % 6 == 0) log_health();
    wl_list_for_each(s, &g_toplevels, toplevel_link) windows++;
    unsigned zero_copy = ahb_swapchain_stats_take();
    unsigned layer_frames = sc_layer_frames_take();
    g_zero_copy_last = zero_copy;
    /* Interpolated frames the compositor added (framegen_bridge.c). They are on screen, so they
     * count there; they are NOT GPU frames from games and never inflate that number. */
    unsigned generated = vkp_framegen_stats_take();
    if (g_stat_frames || g_stat_dmabuf || g_stat_shm || generated) {
        char extra[160] = "";
        int off = 0;
        if (g_zero_copy || zero_copy) off += snprintf(extra + off, sizeof(extra) - (size_t)off, " | %u zero-copy frames", zero_copy);
        /* Frames the compositor put on a display layer through one of its OWN gralloc buffers (the
         * plain layer blit, or the effects chain's result): still hardware-composed, but not
         * zero-copy, so they are counted apart from the line above. */
        if (layer_frames) off += snprintf(extra + off, sizeof(extra) - (size_t)off, " | %u layer frames", layer_frames);
        if (generated) snprintf(extra + off, sizeof(extra) - (size_t)off, " | %u generated frames", generated);
        droiddeck_log("stats", "last 10 s: %u frames on screen (%.1f fps) | %u GPU frames from games | %u window redraws | %d windows open%s",
                   g_stat_frames + generated, (g_stat_frames + generated) / 10.0, g_stat_dmabuf, g_stat_shm, windows, extra);
    }
    /* The perf line, next to the stats line and only when something happened: the compositor thread's
     * time per scene and inside the driver (avg/max), what the base surface did, and how long games
     * waited for their buffers back. See the audit memory for how to read it. */
    {
        struct vkp_perf vp;
        vkp_perf_take(&vp);
        const unsigned drops = sc_layer_drops_take();
#define PERF_MS(sum, n) ((n) ? (double)(sum) / 1e6 / (double)(n) : 0.0)
        if (g_perf.scenes || vp.presents || g_perf.releases || drops)
            droiddeck_log("perf", "last 10 s: %u ticks, %u scenes, %u on screen (copy %u, zero-copy %u, layer copy %u) | "
                       "render_scene %.2f/%.2f ms | base %u black kept, %u presented | acquire %.2f/%.2f ms | "
                       "present %.2f/%.2f ms (%u) | fence wait %.2f/%.2f ms (%u, %u GPU release waits) | "
                       "release %.2f/%.2f ms (%u, %u held) | %u pool drops | "
                       "ring %u frames, avg depth %.1f, %u ticks skipped (full)",
                       g_perf.ticks, g_perf.scenes, g_stat_frames, g_perf.copy_scenes, zero_copy, layer_frames,
                       PERF_MS(g_perf.scene_ns, g_perf.scenes), (double)g_perf.scene_max_ns / 1e6,
                       vp.base_kept, vp.base_presents,
                       PERF_MS(vp.acquire_ns, vp.acquires), (double)vp.acquire_max_ns / 1e6,
                       PERF_MS(vp.present_ns, vp.presents), (double)vp.present_max_ns / 1e6, vp.presents,
                       PERF_MS(vp.wait_ns, vp.waits), (double)vp.wait_max_ns / 1e6, vp.waits, vp.gpu_release_waits,
                       PERF_MS(g_perf.release_ns, g_perf.releases), (double)g_perf.release_max_ns / 1e6,
                       g_perf.releases, g_perf.releases_held, drops,
                       vp.ring_frames, vp.ring_frames ? (double)vp.ring_depth_sum / vp.ring_frames : 0.0, vp.ring_full);
#undef PERF_MS
        memset(&g_perf, 0, sizeof(g_perf));
    }
    /* The pacing line: how steady the picture is (see g_pace). Only while something is being drawn. */
    if (g_pace.ticks || g_pace.commits) {
        const double nominal_ms = (double)nominal_refresh_ns() / 1e6;
        const double cavg = g_pace.commits ? g_pace.cdt_sum / g_pace.commits : 0.0;
        double cvar = g_pace.commits ? g_pace.cdt_sq / g_pace.commits - cavg * cavg : 0.0;
        if (cvar < 0.0) cvar = 0.0;
        droiddeck_log("pacing", "last 10 s: refresh %.2f ms (measured %.2f) | tick lateness avg %.2f / max %.2f ms "
                   "(%u over 4 ms, %u over 8 ms) | %u refreshes without a tick, longest tick gap %.1f ms | "
                   "scene gap in refreshes 1:%u 2:%u 3:%u 4+:%u | %u scenes slower than a refresh | "
                   "game commits %u, interval avg %.1f +- %.1f / max %.1f ms (%u over 1.5x the average)",
                   nominal_ms, (double)g_refresh_ns / 1e6,
                   g_pace.ticks ? (double)g_pace.lat_sum / 1e6 / g_pace.ticks : 0.0, (double)g_pace.lat_max / 1e6,
                   g_pace.late4, g_pace.late8, g_pace.missed, (double)g_pace.gap_max / 1e6,
                   g_pace.scene_gap[0], g_pace.scene_gap[1], g_pace.scene_gap[2], g_pace.scene_gap[3],
                   g_pace.overruns, g_pace.commits, cavg, pace_sqrt(cvar), (double)g_pace.cdt_max / 1e6, g_pace.cslow);
    }
    memset(&g_pace, 0, sizeof(g_pace));
    g_stat_frames = g_stat_dmabuf = g_stat_shm = 0;
    droiddeck_color_stats_tick(); /* HDR evidence for the same window (nothing when the HDR gate is closed) */
    /* A program that asked for dma-buf feedback (EGL's GPU path does, first thing) but has drawn
     * only wl_shm frames since is an OpenGL program whose EGL gave up on the GPU. The software
     * path it fell to has no rasteriser in the Wayland layers, so what it commits is black. */
    for (struct client_info *ci = g_clients; ci; ci = ci->next) {
        if (!ci->asked_feedback || ci->dmabuf_buffers || ci->shm_gl_said || ci->shm_frames < 150)
            continue;
        ci->shm_gl_said = 1;
        droiddeck_log("opengl", "%s asked for GPU buffers but has drawn only software (shared-memory) "
                   "frames: its OpenGL fell back to software rendering, which the Wayland layer cannot "
                   "draw - expect a black picture (main device %u:%u)", ci->name,
                   (unsigned)major(g_main_device), (unsigned)minor(g_main_device));
    }
    wl_event_source_timer_update(g_stats_timer, 10000);
    return 0;
}

/* ------------------------------------------------------------------ test input
 * $XDG_RUNTIME_DIR/test-input is a FIFO for scripted testing from a root shell, in scene
 * (desktop) coordinates: "move X Y", "click X Y", "rclick X Y", "dclick X Y", "down X Y",
 * "up X Y", "rdown X Y", "rup X Y", "rel DX DY" (relative motion, like the app's Relative
 * Mouse path), "key CODE" (evdev), "keydown CODE", "keyup CODE".
 * It lives in the app's private directory, so only the app and root can reach it. */

static char g_test_buf[512];
static size_t g_test_len;

static void test_input_line(const char *line) {
    double x, y;
    unsigned code;
    char cmd[16];
    int n = sscanf(line, "%15s %lf %lf", cmd, &x, &y);

    if (n < 2) return;
    droiddeck_log("test", "input: %s", line);
    if (!strcmp(cmd, "key") || !strcmp(cmd, "keydown") || !strcmp(cmd, "keyup")) {
        code = (unsigned)x;
        if (strcmp(cmd, "keyup")) key_event(code, 1);
        if (strcmp(cmd, "keydown")) key_event(code, 0);
        return;
    }
    if (n < 3) return;
    if (!strcmp(cmd, "move")) pointer_event(x, y, 0, 0);
    else if (!strcmp(cmd, "rel")) pointer_delta(x, y);
    else if (!strcmp(cmd, "down")) pointer_event(x, y, BTN_LEFT, 1);
    else if (!strcmp(cmd, "up")) pointer_event(x, y, BTN_LEFT, 0);
    else if (!strcmp(cmd, "rdown")) pointer_event(x, y, BTN_RIGHT, 1);
    else if (!strcmp(cmd, "rup")) pointer_event(x, y, BTN_RIGHT, 0);
    else if (!strcmp(cmd, "click") || !strcmp(cmd, "rclick") || !strcmp(cmd, "dclick")) {
        uint32_t button = cmd[0] == 'r' ? BTN_RIGHT : BTN_LEFT;
        int times = cmd[0] == 'd' ? 2 : 1;
        pointer_event(x, y, 0, 0);
        for (int i = 0; i < times; i++) {
            pointer_event(x, y, button, 1);
            pointer_event(x, y, button, 0);
        }
    }
}

static int on_test_input(int fd, uint32_t mask, void *data) {
    ssize_t r;
    while ((r = read(fd, g_test_buf + g_test_len, sizeof(g_test_buf) - 1 - g_test_len)) > 0) {
        char *start = g_test_buf, *nl;
        g_test_len += (size_t)r;
        g_test_buf[g_test_len] = 0;
        while ((nl = strchr(start, '\n'))) {
            *nl = 0;
            test_input_line(start);
            start = nl + 1;
        }
        g_test_len = strlen(start);
        memmove(g_test_buf, start, g_test_len);
        if (g_test_len >= sizeof(g_test_buf) - 1) g_test_len = 0; /* overlong line: drop */
    }
    return 0;
}

static void start_test_input(struct wl_event_loop *loop) {
    const char *rt = getenv("XDG_RUNTIME_DIR");
    char path[512];
    int fd;

    if (!rt || !*rt) return;
    snprintf(path, sizeof(path), "%s/test-input", rt);
    unlink(path);
    if (mkfifo(path, 0600) != 0) return;
    /* O_RDWR keeps a writer open ourselves, so a closing test shell never leaves us at EOF. */
    if ((fd = open(path, O_RDWR | O_NONBLOCK | O_CLOEXEC)) < 0) return;
    wl_event_loop_add_fd(loop, fd, WL_EVENT_READABLE, on_test_input, NULL);
}

/* ------------------------------------------------------------------ entry
 * Blocks in the wl event loop, so the JNI wrapper runs it on a dedicated thread.
 * XDG_RUNTIME_DIR must be set by the caller before this runs. */

static struct wl_listener g_client_created = { .notify = on_client_created };

int droiddeck_wayland_run(void) {
    wl_list_init(&g_surfaces);
    wl_list_init(&g_toplevels);
    for (int i = 0; i < 4; i++) wl_list_init(&g_layers[i]);
    wl_list_init(&g_outputs);
    wl_list_init(&g_constraints);
    wl_list_init(&g_relative_pointers);
    open_session_log();

    /* Bring the GPU up before any client can connect: loading Turnip the first time
     * can take many seconds, and it must not stall a client mid-handshake. */
    if (vkp_ready() != 0) WLOGE("renderer unavailable; clients will connect but nothing is drawn");

    struct wl_display *display = wl_display_create();
    if (!display) {
        WLOGE("wl_display_create failed");
        return 1;
    }

    /* Use a FIXED socket name so it always matches the guest's WAYLAND_DISPLAY=wayland-0
     * (wl_display_add_socket_auto would drift to wayland-1/2/… if a stale socket exists,
     * and the guest only ever looks for wayland-0). Unlink any stale socket+lock first so
     * a previous run that didn't clean up can't block the bind. */
    const char *rt = getenv("XDG_RUNTIME_DIR");
    if (rt && *rt) {
        char p[512];
        snprintf(p, sizeof(p), "%s/no-zero-copy", rt);
        if (access(p, F_OK) == 0) g_zero_copy = 0;
        droiddeck_log("layer", "zero-copy presentation %s at launch%s", g_zero_copy ? "on" : "off",
                   g_zero_copy ? "" : " (the file no-zero-copy exists in the runtime directory)");
        snprintf(p, sizeof(p), "%s/wayland-0", rt);      unlink(p);
        snprintf(p, sizeof(p), "%s/wayland-0.lock", rt); unlink(p);
    }
    if (wl_display_add_socket(display, "wayland-0") != 0) {
        WLOGE("add_socket(wayland-0) failed in XDG_RUNTIME_DIR=%s (errno path/perms?)",
              rt ? rt : "(null)");
        return 1;
    }
    droiddeck_log("display", "Wayland compositor listening on %s/wayland-0", rt ? rt : "?");
    wl_display_add_client_created_listener(display, &g_client_created);

    wl_global_create(display, &wl_compositor_interface, 6, NULL, bind_compositor);
    wl_global_create(display, &wl_subcompositor_interface, 1, NULL, bind_subcompositor);
    wl_global_create(display, &wp_viewporter_interface, 1, NULL, bind_viewporter);
    wl_display_init_shm(display); /* wl_shm global + pool/buffer handling */
    /* libdecor binds wl_output at 4; a lower version is a protocol error for the client. */
    wl_global_create(display, &wl_output_interface, 4, NULL, bind_output);
    wl_global_create(display, &xdg_wm_base_interface, 1, NULL, bind_xdg_wm_base);
    wl_global_create(display, &zwlr_layer_shell_v1_interface, 5, NULL, bind_layer_shell);
    wl_global_create(display, &zwp_linux_dmabuf_v1_interface, 4, NULL, bind_dmabuf);
    /* gamescope's Wayland backend refuses a seat older than 8. */
    wl_global_create(display, &wl_seat_interface, 9, NULL, bind_seat);
    wl_global_create(display, &banner_desktop_v1_interface, 1, NULL, bind_desktop);
    wl_global_create(display, &wp_presentation_interface, 2, NULL, bind_presentation);
    wl_global_create(display, &zwp_pointer_constraints_v1_interface, 1, NULL, bind_pointer_constraints);
    wl_global_create(display, &zwp_relative_pointer_manager_v1_interface, 1, NULL, bind_relative_pointer_manager);
    droiddeck_ext_init(display); /* clipboard, text input, toplevel icons (own files, see droiddeck_ext.h) */
    ahb_swapchain_init(display); /* zero-copy layers: banner_ahb_v1, advertised whenever a display
                                  * layer is possible; the mode event carries the live switch
                                  * (ahb_swapchain.h) */
    droiddeck_color_init(display);  /* HDR10 (opt-in): decides the gate from the app's request + the
                                  * display + the layer path above; creates wp_color_manager_v1
                                  * only when it is open (droiddeck_color.h). Before any client can
                                  * bind zwp_linux_dmabuf_v1, whose table it widens. */
    wl_list_init(&g_pending_releases);
    g_release_timer_fd = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    if (g_release_timer_fd >= 0)
        g_release_source = wl_event_loop_add_fd(wl_display_get_event_loop(display), g_release_timer_fd,
                                                WL_EVENT_READABLE, on_release_timer, NULL);

    /* Input injection: the Android UI thread writes events to g_input_pipe[1];
     * the wl event loop drains them on this thread. */
    g_display = display;
    if (pipe2(g_input_pipe, O_CLOEXEC | O_NONBLOCK) == 0) {
        wl_event_loop_add_fd(wl_display_get_event_loop(display), g_input_pipe[0],
                             WL_EVENT_READABLE, on_input_readable, NULL);
    } else {
        WLOGE("input pipe creation failed");
    }
    start_test_input(wl_display_get_event_loop(display));
    if ((g_stats_timer = wl_event_loop_add_timer(wl_display_get_event_loop(display), on_stats_timer, NULL)))
        wl_event_source_timer_update(g_stats_timer, 10000);

    wl_display_run(display); /* blocks, dispatches the event loop */

    wl_display_destroy(display);
    return 0;
}

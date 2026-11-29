#include "window_present.h"
#include "gl_framebuffer.h"
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <android/hardware_buffer.h>
#include "vortek_log.h"

#define MAX_WINDOW_TARGETS 8

typedef struct WindowTarget {
    GLContext* context;
    int windowId;
    void* ahb;
    EGLImageKHR image;
    GLuint texture;
    GLuint fbo;
} WindowTarget;

static WindowTarget targets[MAX_WINDOW_TARGETS];
static pthread_mutex_t targetsMutex = PTHREAD_MUTEX_INITIALIZER;

static PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC pEglGetNativeClientBuffer;
static PFNEGLCREATEIMAGEKHRPROC pEglCreateImage;
static PFNEGLDESTROYIMAGEKHRPROC pEglDestroyImage;
static PFNGLEGLIMAGETARGETTEXTURE2DOESPROC pImageTargetTexture2D;

static bool loadEglFunctions() {
    if (pEglGetNativeClientBuffer && pEglCreateImage && pEglDestroyImage && pImageTargetTexture2D) return true;
    pEglGetNativeClientBuffer = (PFNEGLGETNATIVECLIENTBUFFERANDROIDPROC)eglGetProcAddress("eglGetNativeClientBufferANDROID");
    pEglCreateImage = (PFNEGLCREATEIMAGEKHRPROC)eglGetProcAddress("eglCreateImageKHR");
    pEglDestroyImage = (PFNEGLDESTROYIMAGEKHRPROC)eglGetProcAddress("eglDestroyImageKHR");
    pImageTargetTexture2D = (PFNGLEGLIMAGETARGETTEXTURE2DOESPROC)eglGetProcAddress("glEGLImageTargetTexture2DOES");
    bool ok = pEglGetNativeClientBuffer && pEglCreateImage && pEglDestroyImage && pImageTargetTexture2D;
    if (!ok) vortekLog("gladio: fungsi EGL/AHB tidak lengkap (clientBuf=%p image=%p destroy=%p target=%p)", (void*)pEglGetNativeClientBuffer, (void*)pEglCreateImage, (void*)pEglDestroyImage, (void*)pImageTargetTexture2D);
    return ok;
}

static void destroyTarget(WindowTarget* t) {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (t->fbo) glDeleteFramebuffers(1, &t->fbo);
    if (t->texture) glDeleteTextures(1, &t->texture);
    if (t->image && pEglDestroyImage) pEglDestroyImage(display, t->image);
    memset(t, 0, sizeof(*t));
}

static WindowTarget* findTarget(GLContext* context, int windowId) {
    for (int i = 0; i < MAX_WINDOW_TARGETS; i++)
        if (targets[i].context == context && targets[i].windowId == windowId) return &targets[i];
    return NULL;
}

static WindowTarget* acquireTarget(GLContext* context, int windowId) {
    WindowTarget* t = findTarget(context, windowId);
    if (t) return t;
    for (int i = 0; i < MAX_WINDOW_TARGETS; i++) {
        if (!targets[i].context) { targets[i].context = context; targets[i].windowId = windowId; return &targets[i]; }
    }
    // penuh: pakai ulang slot pertama milik context ini
    for (int i = 0; i < MAX_WINDOW_TARGETS; i++) {
        if (targets[i].context == context) {
            destroyTarget(&targets[i]);
            targets[i].context = context; targets[i].windowId = windowId;
            return &targets[i];
        }
    }
    return NULL;
}

static bool windowSizeMatches(GLContext* context, int windowId, short width, short height) {
    JMethods* jm = &context->jmethods;
    jshortArray arr = (*jm->env)->CallObjectMethod(jm->env, jm->obj, jm->getWindowSize, windowId);
    if (!arr) return false;
    jshort size[2];
    (*jm->env)->GetShortArrayRegion(jm->env, arr, 0, 2, size);
    (*jm->env)->DeleteLocalRef(jm->env, arr);
    return size[0] == width && size[1] == height;
}

bool gd_blitToWindow(GLContext* context, int windowId, short width, short height, GLuint displayBuffer) {
    if (displayBuffer == 0 || width <= 0 || height <= 0) return true;
    if (!windowSizeMatches(context, windowId, width, height)) return false;
    if (!loadEglFunctions()) return true;

    JMethods* jm = &context->jmethods;
    void* ahb = (void*)(*jm->env)->CallLongMethod(jm->env, jm->obj, jm->getWindowHardwareBuffer, windowId, JNI_TRUE);
    if (!ahb) { vortekLog("gladio: window 0x%x tidak punya AHardwareBuffer", windowId); return true; }

    pthread_mutex_lock(&targetsMutex);
    WindowTarget* t = acquireTarget(context, windowId);
    if (!t) { pthread_mutex_unlock(&targetsMutex); return true; }

    if (t->ahb != ahb) { // AHB baru (ukuran/format window berubah): bangun ulang EGLImage + FBO
        destroyTarget(t);
        t->context = context; t->windowId = windowId;
        EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        EGLClientBuffer clientBuf = pEglGetNativeClientBuffer((const struct AHardwareBuffer*)ahb);
        const EGLint attrs[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
        t->image = pEglCreateImage(display, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, clientBuf, attrs);
        if (t->image == EGL_NO_IMAGE_KHR) {
            vortekLog("gladio: eglCreateImageKHR gagal untuk window 0x%x (egl=0x%x)", windowId, eglGetError());
            t->image = 0;
            pthread_mutex_unlock(&targetsMutex);
            return true;
        }
        glGenTextures(1, &t->texture);
        glBindTexture(GL_TEXTURE_2D, t->texture);
        pImageTargetTexture2D(GL_TEXTURE_2D, (GLeglImageOES)t->image);
        glBindTexture(GL_TEXTURE_2D, 0);
        glGenFramebuffers(1, &t->fbo);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, t->fbo);
        glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t->texture, 0);
        GLenum status = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER);
        vortekLog("gladio: target window 0x%x %dx%d ahb=%p fbo=%u status=0x%x", windowId, width, height, ahb, t->fbo, status);
        t->ahb = ahb;
    }
    GLuint fbo = t->fbo;
    pthread_mutex_unlock(&targetsMutex);

    GLboolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    if (scissor) glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, displayBuffer);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
    // GL berorientasi bawah-atas, memori window atas-bawah: balik sumbu Y saat blit.
    glBlitFramebuffer(0, 0, width, height, 0, height, width, 0, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    if (scissor) glEnable(GL_SCISSOR_TEST);
    glFinish(); // X++ langsung membaca AHB setelah Present: pastikan blit sudah selesai
    // kembalikan binding draw milik klien lewat pembungkus gladio (juga menjaga state tercatat)
    GLFramebuffer_bind(GL_DRAW_FRAMEBUFFER, currentRenderer->clientState.framebuffer[indexOfGLTarget(GL_DRAW_FRAMEBUFFER)]);

    (*jm->env)->CallVoidMethod(jm->env, jm->obj, jm->presentWindowContent, windowId);
    return true;
}

void gd_releaseWindowTargets(GLContext* context) {
    pthread_mutex_lock(&targetsMutex);
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    for (int i = 0; i < MAX_WINDOW_TARGETS; i++) {
        if (targets[i].context != context) continue;
        if (targets[i].image && pEglDestroyImage) pEglDestroyImage(display, targets[i].image);
        memset(&targets[i], 0, sizeof(targets[i]));
    }
    pthread_mutex_unlock(&targetsMutex);
}

#include <EGL/egl.h>

// Di Winlator ini adalah context EGL renderer X server Java (untuk berbagi tekstur). X++ memakai AHardwareBuffer untuk
// pertukaran gambar, jadi tidak ada context yang dibagi.
EGLContext globalEGLContext = EGL_NO_CONTEXT;

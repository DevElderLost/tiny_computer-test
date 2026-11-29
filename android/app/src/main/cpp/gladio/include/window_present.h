#pragma once
#include "gl_context.h"

// Salin isi displayBuffer (GL, bawah-atas) ke AHardwareBuffer window X++ (atas-bawah) lalu minta X++ menampilkannya.
// Mengembalikan false bila ukuran window sudah berubah dari ukuran displayBuffer (pemanggil membuat ulang displayBuffer).
bool gd_blitToWindow(GLContext* context, int windowId, short width, short height, GLuint displayBuffer);
// Lepas EGLImage/tekstur/FBO window milik context (dipanggil saat context dihancurkan).
void gd_releaseWindowTargets(GLContext* context);

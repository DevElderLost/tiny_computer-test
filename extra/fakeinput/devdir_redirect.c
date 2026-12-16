/*
 * libtinydevdir: pengalihan /dev/input dan /dev untuk Wine bionic tanpa proot (logika "devinput" Winlator).
 *
 * winebus (mode langsung) memanggil opendir("/dev/input"), opendir("/dev") dan inotify_add_watch("/dev");
 * SELinux menolaknya (EACCES) walau libfakeinput paket core sudah mengalihkan open/stat/scandir. Lib ini
 * di-preload SETELAH libfakeinput dan hanya memuat tiga hook itu. Sengaja C murni: tanpa libstdc++,
 * tanpa constructor, tanpa thread, tanpa mutex, tanpa state global selain dlsym malas - ia masuk ke
 * SETIAP proses Wine (wineserver, FEX, launcher) dan tidak boleh bisa menggantung.
 *
 * Aktif hanya bila FAKE_BIONIC_DEVDIR=1 dan FAKE_EVDEV_DIR ada; selain itu semua panggilan diteruskan apa adanya.
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#define EXPORT __attribute__((visibility("default")))

static int redirect_on(void) {
  const char *on = getenv("FAKE_BIONIC_DEVDIR");
  const char *dir = getenv("FAKE_EVDEV_DIR");
  return on && *on && strcmp(on, "0") != 0 && dir && *dir;
}

static int is_dev_input(const char *p) { return p && (!strcmp(p, "/dev/input") || !strcmp(p, "/dev/input/")); }
static int is_dev_root(const char *p) { return p && (!strcmp(p, "/dev") || !strcmp(p, "/dev/")); }
static int denied(int err) { return err == EACCES || err == EPERM || err == ENOENT; }

/* Folder kosong pengganti /dev: saudara folder node evdev palsu (<FAKE_EVDEV_DIR>/../devdir). */
static const char *dev_fallback(char *buf, size_t size) {
  const char *dir = getenv("FAKE_EVDEV_DIR");
  if (snprintf(buf, size, "%s/../devdir", dir) >= (int)size) return NULL;
  syscall(SYS_mkdirat, AT_FDCWD, buf, 0755); /* EEXIST dan balapan antarproses tidak masalah */
  return buf;
}

EXPORT DIR *opendir(const char *name) {
  static DIR *(*real)(const char *);
  if (!real) real = (DIR * (*)(const char *)) dlsym(RTLD_NEXT, "opendir");
  if (!real) { errno = ENOSYS; return NULL; }
  if (!redirect_on()) return real(name);

  if (is_dev_input(name)) return real(getenv("FAKE_EVDEV_DIR"));

  DIR *dir = real(name);
  if (!dir && is_dev_root(name) && denied(errno)) {
    int err = errno;
    char buf[4096];
    const char *fb = dev_fallback(buf, sizeof(buf));
    if (fb) dir = real(fb);
    if (!dir) errno = err;
  }
  return dir;
}

EXPORT int inotify_add_watch(int fd, const char *pathname, uint32_t mask) {
  static int (*real)(int, const char *, uint32_t);
  if (!real) real = (int (*)(int, const char *, uint32_t)) dlsym(RTLD_NEXT, "inotify_add_watch");
  if (!real) { errno = ENOSYS; return -1; }
  if (!redirect_on() || !is_dev_root(pathname)) return real(fd, pathname, mask);

  int ret = real(fd, pathname, mask);
  if (ret < 0 && denied(errno)) {
    int err = errno;
    char buf[4096];
    const char *fb = dev_fallback(buf, sizeof(buf));
    if (fb) ret = real(fd, fb, mask);
    if (ret < 0) errno = err;
  }
  return ret;
}

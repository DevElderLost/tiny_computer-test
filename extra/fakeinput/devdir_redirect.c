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
#include <stdarg.h>
#include <sys/syscall.h>
#include <sys/vfs.h>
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

/*
 * Sysfs/udev palsu untuk node evdev (logika FakeEvdevSysfs Winlator). Tanpa proot, realpath("/sys/class/input/eventN")
 * milik winebus berakhir di sysfs ASLI HP (mis. tombol power), sehingga udev_device gagal dibuat dan pad tidak muncul.
 */
#define FAKE_SYSFS_MAGIC 0x62656572

static const char *sysfs_root(void) {
  const char *root = getenv("FAKE_EVDEV_SYSFS_DIR");
  return redirect_on() && root && *root ? root : NULL;
}

static int starts(const char *p, const char *prefix) { return !strncmp(p, prefix, strlen(prefix)); }

static const char *redirect_sys(const char *p, char *buf, size_t size) {
  const char *root = sysfs_root();
  if (!root || !p) return p;
  if (!starts(p, "/sys/class/input") && !starts(p, "/sys/devices/droidinput") && !starts(p, "/sys/dev/char/13:") &&
      !starts(p, "/run/udev/data/c13:"))
    return p;
  return snprintf(buf, size, "%s%s", root, p) < (int)size ? buf : p;
}

/* Buang awalan folder palsu dari hasil realpath/readlink supaya pemanggil tetap melihat /sys/... */
static size_t strip_root(char *s, size_t len) {
  const char *root = sysfs_root();
  if (!root) return len;
  size_t n = strlen(root);
  if (len <= n || strncmp(s, root, n) || s[n] != '/') return len;
  memmove(s, s + n, len - n);
  return len - n;
}

#define REAL(ret, name, ...)                                      \
  static ret (*real)(__VA_ARGS__);                                \
  if (!real) real = (ret(*)(__VA_ARGS__))dlsym(RTLD_NEXT, #name); \
  char path_buf[4096]

#define SYS(p) redirect_sys((p), path_buf, sizeof(path_buf))

EXPORT char *realpath(const char *path, char *resolved) {
  REAL(char *, realpath, const char *, char *);
  const char *to = SYS(path);
  char *out = real(to, resolved);
  if (out && to != path) out[strip_root(out, strlen(out))] = '\0';
  return out;
}

EXPORT ssize_t readlink(const char *path, char *buf, size_t size) {
  REAL(ssize_t, readlink, const char *, char *, size_t);
  ssize_t n = real(SYS(path), buf, size);
  return n > 0 ? (ssize_t)strip_root(buf, (size_t)n) : n;
}

EXPORT int stat(const char *path, struct stat *st) {
  REAL(int, stat, const char *, struct stat *);
  return real(SYS(path), st);
}

EXPORT int lstat(const char *path, struct stat *st) {
  REAL(int, lstat, const char *, struct stat *);
  return real(SYS(path), st);
}

EXPORT int access(const char *path, int mode) {
  REAL(int, access, const char *, int);
  return real(SYS(path), mode);
}

EXPORT FILE *fopen(const char *path, const char *mode) {
  REAL(FILE *, fopen, const char *, const char *);
  return real(SYS(path), mode);
}

#define OPEN_MODE(flags)                     \
  mode_t mode = 0;                           \
  if ((flags) & (O_CREAT | O_TMPFILE)) {     \
    va_list ap;                              \
    va_start(ap, flags);                     \
    mode = (mode_t)va_arg(ap, int);          \
    va_end(ap);                              \
  }

EXPORT int open(const char *path, int flags, ...) {
  REAL(int, open, const char *, int, ...);
  OPEN_MODE(flags)
  return real(SYS(path), flags, mode);
}

EXPORT int openat(int dirfd, const char *path, int flags, ...) {
  REAL(int, openat, int, const char *, int, ...);
  OPEN_MODE(flags)
  return real(dirfd, SYS(path), flags, mode);
}

/* varian FORTIFY yang dipakai kode hasil NDK */
int __open_2(const char *, int);
int __openat_2(int, const char *, int);
EXPORT int __open_2(const char *path, int flags) { return open(path, flags); }
EXPORT int __openat_2(int dirfd, const char *path, int flags) { return openat(dirfd, path, flags); }

/* libudev hanya menerima direktori yang berada di sysfs (diperiksa lewat statfs/fstatfs) */
EXPORT int statfs(const char *path, struct statfs *st) {
  REAL(int, statfs, const char *, struct statfs *);
  const char *to = SYS(path);
  int r = real(to, st);
  if (!r && to != path) st->f_type = FAKE_SYSFS_MAGIC;
  return r;
}

EXPORT int fstatfs(int fd, struct statfs *st) {
  static int (*real)(int, struct statfs *);
  static ssize_t (*real_readlink)(const char *, char *, size_t);
  if (!real) real = (int (*)(int, struct statfs *))dlsym(RTLD_NEXT, "fstatfs");
  if (!real_readlink) real_readlink = (ssize_t(*)(const char *, char *, size_t))dlsym(RTLD_NEXT, "readlink");
  int r = real(fd, st);
  const char *root = sysfs_root();
  if (!r && root) {
    char link[64], target[4096];
    snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    ssize_t n = real_readlink(link, target, sizeof(target) - 1);
    if (n > 0) {
      target[n] = '\0';
      if (starts(target, root) && starts(target + strlen(root), "/sys/")) st->f_type = FAKE_SYSFS_MAGIC;
    }
  }
  return r;
}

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

  char sys_buf[4096];
  name = redirect_sys(name, sys_buf, sizeof(sys_buf));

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

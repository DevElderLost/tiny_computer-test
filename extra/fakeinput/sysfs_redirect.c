/*
 * libtinysysfs: sysfs/udev palsu untuk backend evdev winebus di Wine bionic (tanpa proot).
 * HANYA di-preload bila backend pad = evdev, supaya mode lain tidak tersentuh.
 *
 * Masuk ke setiap proses Wine, jadi jalur terusan (open/stat/access/...) memakai syscall langsung: tanpa dlsym,
 * tanpa malloc, aman dipanggil sangat awal atau dari signal handler, dan hemat stack.
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/vfs.h>
#include <unistd.h>

#define EXPORT __attribute__((visibility("default")))
#define FAKE_SYSFS_MAGIC 0x62656572
#define BUF 512

static int starts(const char *p, const char *prefix) { return !strncmp(p, prefix, strlen(prefix)); }

static const char *sysfs_root(void) {
  const char *root = getenv("FAKE_EVDEV_SYSFS_DIR");
  return root && *root ? root : NULL;
}

static const char *redirect(const char *p, char *buf) {
  if (!p || (p[0] != '/') || (p[1] != 's' && p[1] != 'r')) return p;
  if (!starts(p, "/sys/class/input") && !starts(p, "/sys/devices/droidinput") && !starts(p, "/sys/dev/char/13:") &&
      !starts(p, "/run/udev/data/c13:"))
    return p;
  const char *root = sysfs_root();
  if (!root) return p;
  size_t a = strlen(root), b = strlen(p);
  if (a + b >= BUF) return p;
  memcpy(buf, root, a);
  memcpy(buf + a, p, b + 1);
  return buf;
}

static size_t strip_root(char *s, size_t len) {
  const char *root = sysfs_root();
  if (!root) return len;
  size_t n = strlen(root);
  if (len <= n || strncmp(s, root, n) || s[n] != '/') return len;
  memmove(s, s + n, len - n);
  return len - n;
}

static int sys_openat(int dirfd, const char *path, int flags, mode_t mode) {
  char buf[BUF];
  return (int)syscall(SYS_openat, dirfd, redirect(path, buf), flags, mode);
}

#define OPEN_MODE(flags)                       \
  mode_t mode = 0;                             \
  if ((flags) & (O_CREAT | O_TMPFILE)) {       \
    va_list ap;                                \
    va_start(ap, flags);                       \
    mode = (mode_t)va_arg(ap, int);            \
    va_end(ap);                                \
  }

EXPORT int open(const char *path, int flags, ...) {
  OPEN_MODE(flags)
  return sys_openat(AT_FDCWD, path, flags, mode);
}

EXPORT int openat(int dirfd, const char *path, int flags, ...) {
  OPEN_MODE(flags)
  return sys_openat(dirfd, path, flags, mode);
}

int __open_2(const char *, int);
int __openat_2(int, const char *, int);
EXPORT int __open_2(const char *path, int flags) { return sys_openat(AT_FDCWD, path, flags, 0); }
EXPORT int __openat_2(int dirfd, const char *path, int flags) { return sys_openat(dirfd, path, flags, 0); }

EXPORT int stat(const char *path, struct stat *st) {
  char buf[BUF];
  return (int)syscall(SYS_newfstatat, AT_FDCWD, redirect(path, buf), st, 0);
}

EXPORT int lstat(const char *path, struct stat *st) {
  char buf[BUF];
  return (int)syscall(SYS_newfstatat, AT_FDCWD, redirect(path, buf), st, AT_SYMLINK_NOFOLLOW);
}

EXPORT int access(const char *path, int mode) {
  char buf[BUF];
  return (int)syscall(SYS_faccessat, AT_FDCWD, redirect(path, buf), mode);
}

EXPORT ssize_t readlink(const char *path, char *out, size_t size) {
  char buf[BUF];
  ssize_t n = (ssize_t)syscall(SYS_readlinkat, AT_FDCWD, redirect(path, buf), out, size);
  return n > 0 ? (ssize_t)strip_root(out, (size_t)n) : n;
}

EXPORT int statfs(const char *path, struct statfs *st) {
  char buf[BUF];
  const char *to = redirect(path, buf);
  int r = (int)syscall(SYS_statfs, to, st);
  if (!r && to != path) st->f_type = FAKE_SYSFS_MAGIC;
  return r;
}

EXPORT int fstatfs(int fd, struct statfs *st) {
  int r = (int)syscall(SYS_fstatfs, fd, st);
  const char *root = sysfs_root();
  if (!r && root) {
    char link[64], target[BUF];
    snprintf(link, sizeof(link), "/proc/self/fd/%d", fd);
    ssize_t n = (ssize_t)syscall(SYS_readlinkat, AT_FDCWD, link, target, sizeof(target) - 1);
    if (n > 0) {
      target[n] = '\0';
      if (starts(target, root) && starts(target + strlen(root), "/sys/")) st->f_type = FAKE_SYSFS_MAGIC;
    }
  }
  return r;
}

/* Tiga fungsi libc di bawah tidak punya padanan syscall; dlsym dipanggil saat pertama dipakai. */
EXPORT char *realpath(const char *path, char *resolved) {
  static char *(*real)(const char *, char *);
  if (!real) real = (char *(*)(const char *, char *))dlsym(RTLD_NEXT, "realpath");
  char buf[BUF];
  const char *to = redirect(path, buf);
  char *out = real(to, resolved);
  if (out && to != path) out[strip_root(out, strlen(out))] = '\0';
  return out;
}

EXPORT FILE *fopen(const char *path, const char *mode) {
  static FILE *(*real)(const char *, const char *);
  if (!real) real = (FILE * (*)(const char *, const char *)) dlsym(RTLD_NEXT, "fopen");
  char buf[BUF];
  return real(redirect(path, buf), mode);
}

EXPORT DIR *opendir(const char *name) {
  static DIR *(*real)(const char *);
  if (!real) real = (DIR * (*)(const char *)) dlsym(RTLD_NEXT, "opendir");
  char buf[BUF];
  return real(redirect(name, buf));
}

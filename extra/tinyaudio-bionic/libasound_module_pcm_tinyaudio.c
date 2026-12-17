/*
 * libasound_module_pcm_tinyaudio.so - plugin ALSA (ioplug) untuk guest Debian di Tiny Computer.
 *
 * Mengirim PCM ke server audio native aplikasi Android lewat soket unix (lihat tinyaudio_proto.h).
 * Dipakai SDL2/ALSA (PPSSPP), Dolphin (backend ALSA/cubeb-alsa), Wine (winealsa), dll. tanpa PulseAudio.
 *
 * Desain anti "suara hilang" dan anti "keresek":
 *  - hw_ptr = jumlah frame yang BENAR-BENAR sudah diputar Android (rekaman dari server). Aplikasi ditahan
 *    oleh jam audio perangkat; buffer tidak pernah meluap dan tidak pernah dibuang diam-diam.
 *  - Bila server hilang (aplikasi Android dimulai ulang, rute audio berganti, soket putus) plugin TIDAK
 *    gagal: ia beralih ke mode simulasi berjam waktu nyata (aplikasi tidak macet dan tidak berlari
 *    kencang) dan mencoba menyambung lagi tiap 500 ms. Begitu server kembali, suara hidup lagi sendiri.
 *  - Semua I/O non-blocking + MSG_NOSIGNAL, tanpa SIGPIPE yang bisa mematikan emulator.
 *
 * Konfigurasi (asound.conf):  pcm.tinyaudio_raw { type tinyaudio  socket "/tmp/.tinyaudio" }
 * Env: TINYAUDIO_SOCKET menimpa jalur soket.
 */
#define _GNU_SOURCE
#include <alsa/asoundlib.h>
#include <alsa/pcm_external.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/timerfd.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#include "tinyaudio_proto.h"

/*
 * Jangan memakai SNDERR milik header ALSA: header baru (alsa-lib >= 1.2.10, mis. di runner CI) mengubahnya menjadi
 * snd_lib_log(), simbol yang TIDAK ada di libasound.so.2 milik imagefs bionic -> dlopen plugin gagal
 * ("cannot locate symbol snd_lib_log") dan game tidak bersuara. Pesan galat ditulis langsung ke stderr.
 */
#undef SNDERR
#define SNDERR(...) do { fprintf(stderr, "tinyaudio: " __VA_ARGS__); fputc('\n', stderr); } while (0)

#define RETRY_NS (500LL * 1000 * 1000)

typedef struct {
    snd_pcm_ioplug_t io;
    char path[108];
    int sock;                 /* -1 = tidak tersambung (mode simulasi) */
    int tfd;                  /* timerfd: dasar poll untuk ALSA */
    uint64_t written;         /* frame yang sudah ditulis aplikasi sejak prepare */
    uint64_t consumed;        /* frame yang dianggap sudah diputar (monoton) */
    uint64_t reported;        /* posisi yang sudah dilaporkan ke ALSA (lihat ta_pointer) */
    uint64_t base;            /* consumed = base + ack saat tersambung */
    uint64_t ack;             /* rekaman terakhir dari server */
    uint8_t ackbuf[8];
    int ackn;
    uint64_t sim_c0;          /* consumed saat simulasi dimulai */
    int64_t sim_t0;           /* ns monotonic saat simulasi dimulai */
    int64_t last_try;         /* ns percobaan sambung terakhir */
    int prepared;
    unsigned frame_bytes;
} ta_t;

static int64_t now_ns(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void ta_close_sock(ta_t *t)
{
    if (t->sock >= 0) { close(t->sock); t->sock = -1; }
    t->ackn = 0;
}

static void ta_enter_sim(ta_t *t)
{
    ta_close_sock(t);
    t->sim_c0 = t->consumed;
    t->sim_t0 = now_ns();
}

static int send_all(ta_t *t, const void *p, size_t n)
{
    const char *c = p;
    int64_t deadline = now_ns() + 200LL * 1000 * 1000; /* batas 200 ms: server macet dianggap putus */
    while (n) {
        ssize_t r = send(t->sock, c, n, MSG_NOSIGNAL | MSG_DONTWAIT);
        if (r > 0) { c += r; n -= (size_t)r; continue; }
        if (r < 0 && errno == EINTR) continue;
        if (r < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            if (now_ns() > deadline) return -1;
            struct pollfd pf = { .fd = t->sock, .events = POLLOUT };
            poll(&pf, 1, 20);
            continue;
        }
        return -1;
    }
    return 0;
}

static int ta_try_connect(ta_t *t)
{
    t->last_try = now_ns();
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return -1;
    struct sockaddr_un sa;
    memset(&sa, 0, sizeof sa);
    sa.sun_family = AF_UNIX;
    snprintf(sa.sun_path, sizeof sa.sun_path, "%s", t->path);
    if (connect(fd, (struct sockaddr *)&sa, sizeof sa) < 0) { close(fd); return -1; }
    int sz = 256 * 1024;
    setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sz, sizeof sz);
    t->sock = fd;
    struct ta_hello h = {
        .magic = TA_MAGIC, .rate = t->io.rate, .channels = (uint16_t)t->io.channels,
        .format = t->io.format == SND_PCM_FORMAT_FLOAT_LE ? TA_FMT_F32LE : TA_FMT_S16LE,
        .period_frames = (uint32_t)t->io.period_size, .buffer_frames = (uint32_t)t->io.buffer_size,
    };
    if (send_all(t, &h, sizeof h) < 0) { ta_close_sock(t); return -1; }
    return 0;
}

static void ta_drain_acks(ta_t *t)
{
    while (t->sock >= 0) {
        ssize_t r = recv(t->sock, t->ackbuf + t->ackn, 8 - t->ackn, MSG_DONTWAIT);
        if (r > 0) {
            t->ackn += (int)r;
            if (t->ackn == 8) {
                uint64_t v;
                memcpy(&v, t->ackbuf, 8);
                t->ackn = 0;
                if (v > t->ack) t->ack = v;
            }
            continue;
        }
        if (r == 0) { ta_enter_sim(t); return; }          /* server menutup */
        if (errno == EINTR) continue;
        if (errno != EAGAIN && errno != EWOULDBLOCK) ta_enter_sim(t);
        return;
    }
}

static void ta_update(ta_t *t)
{
    uint64_t c;
    if (t->sock >= 0) {
        ta_drain_acks(t);
    }
    if (t->sock >= 0) {
        c = t->base + t->ack;
    } else {
        int64_t now = now_ns();
        if (t->prepared && now - t->last_try > RETRY_NS && ta_try_connect(t) == 0) {
            /* server kembali: buang sisa yang tertahan, lanjut dari titik tulis sekarang */
            t->base = t->written;
            t->ack = 0;
            c = t->written;
        } else {
            c = t->sim_c0 + (uint64_t)((now - t->sim_t0) * (int64_t)t->io.rate / 1000000000LL);
        }
    }
    if (c > t->written) c = t->written;
    if (c > t->consumed) t->consumed = c;
}

static void ta_clear_timer(ta_t *t)
{
    uint64_t e;
    while (read(t->tfd, &e, sizeof e) > 0) {}
}

static snd_pcm_sframes_t ta_pointer(snd_pcm_ioplug_t *io)
{
    ta_t *t = io->private_data;
    ta_clear_timer(t);
    ta_update(t);
    /* ALSA menghitung kemajuan dari selisih posisi MODULO buffer_size: maju tepat satu buffer penuh (buffer terisi penuh
     * lalu habis diputar saat game tersendat) terbaca 0. Buffer dianggap tetap penuh, aplikasi berhenti menulis, dan
     * suara hilang permanen. Maka satu kali lapor paling jauh buffer_size - 1; sisanya dilaporkan pada panggilan berikut. */
    uint64_t step = t->consumed - t->reported;
    if (step >= io->buffer_size) step = io->buffer_size - 1;
    /* jangan melewati posisi tulis ALSA: setelah rewind, server masih memutar data yang sudah ditarik kembali */
    uint64_t appl = io->appl_ptr;
    if (t->reported + step > appl) step = appl > t->reported ? appl - t->reported : 0;
    t->reported += step;
    return (snd_pcm_sframes_t)(t->reported % io->buffer_size);
}

static snd_pcm_sframes_t ta_transfer(snd_pcm_ioplug_t *io, const snd_pcm_channel_area_t *areas,
                                     snd_pcm_uframes_t offset, snd_pcm_uframes_t size)
{
    ta_t *t = io->private_data;
    const char *src = (const char *)areas->addr + (areas->first + areas->step * offset) / 8;
    if (t->sock < 0) ta_update(t);          /* kesempatan menyambung lagi */
    /* winealsa memanggil snd_pcm_rewind() saat AudioClient Stop lalu menulis ulang data yang sama. Data itu sudah ada di
     * server; bila dikirim dan dihitung lagi, posisi putar mendahului posisi tulis ALSA dan aliran macet. */
    uint64_t appl = io->appl_ptr;
    snd_pcm_uframes_t skip = 0;
    if (t->written > appl) skip = t->written - appl < size ? (snd_pcm_uframes_t)(t->written - appl) : size;
    if (t->sock >= 0 && size > skip && send_all(t, src + skip * t->frame_bytes, (size - skip) * t->frame_bytes) < 0)
        ta_enter_sim(t);
    t->written += size - skip;
    return (snd_pcm_sframes_t)size;
}

static int ta_prepare(snd_pcm_ioplug_t *io)
{
    ta_t *t = io->private_data;
    ta_close_sock(t);
    t->written = t->consumed = t->reported = t->base = t->ack = 0;
    t->frame_bytes = io->channels * (io->format == SND_PCM_FORMAT_FLOAT_LE ? 4 : 2);
    t->prepared = 1;
    t->sim_c0 = 0;
    t->sim_t0 = now_ns();
    if (ta_try_connect(t) < 0) t->sim_t0 = now_ns();
    ta_clear_timer(t);
    /* interval timer ~ seperempat period supaya snd_pcm_wait bangun tepat waktu */
    int64_t ns = (int64_t)io->period_size * 1000000000LL / (io->rate ? io->rate : 48000) / 4;
    if (ns < 1000000) ns = 1000000;
    if (ns > 10000000) ns = 10000000;
    struct itimerspec it = { .it_interval = { 0, (long)ns }, .it_value = { 0, (long)ns } };
    timerfd_settime(t->tfd, 0, &it, NULL);
    return 0;
}

static int ta_start(snd_pcm_ioplug_t *io) { (void)io; return 0; }

static int ta_stop(snd_pcm_ioplug_t *io)
{
    ta_t *t = io->private_data;
    ta_close_sock(t);           /* menutup sambungan = membuang sisa buffer di server */
    t->prepared = 0;
    return 0;
}

static int ta_drain(snd_pcm_ioplug_t *io)
{
    ta_t *t = io->private_data;
    int64_t deadline = now_ns() + 2000LL * 1000 * 1000;
    while (now_ns() < deadline) {
        ta_update(t);
        /* toleransi 4 frame: sisa di dalam filter resampler server tidak dihitung diputar */
        if (t->consumed + 4 >= t->written) break;
        usleep(2000);
    }
    return 0;
}

static int ta_close(snd_pcm_ioplug_t *io)
{
    ta_t *t = io->private_data;
    ta_close_sock(t);
    if (t->tfd >= 0) close(t->tfd);
    free(t);
    return 0;
}

static int ta_hw_params(snd_pcm_ioplug_t *io, snd_pcm_hw_params_t *p)
{
    (void)io; (void)p;
    return 0;
}

static const snd_pcm_ioplug_callback_t ta_callback = {
    .start = ta_start, .stop = ta_stop, .drain = ta_drain, .pointer = ta_pointer,
    .transfer = ta_transfer, .close = ta_close, .hw_params = ta_hw_params, .prepare = ta_prepare,
};

SND_PCM_PLUGIN_DEFINE_FUNC(tinyaudio)
{
    snd_config_iterator_t i, next;
    const char *sock = getenv("TINYAUDIO_SOCKET");
    if (!sock) sock = "/tmp/.tinyaudio";
    snd_config_for_each(i, next, conf) {
        snd_config_t *n = snd_config_iterator_entry(i);
        const char *id;
        if (snd_config_get_id(n, &id) < 0) continue;
        if (!strcmp(id, "comment") || !strcmp(id, "type") || !strcmp(id, "hint")) continue;
        if (!strcmp(id, "socket")) {
            /* TINYAUDIO_SOCKET (env) menimpa isi konfigurasi; parameter "socket" tetap harus diterima, bukan dianggap galat. */
            if (!getenv("TINYAUDIO_SOCKET") && snd_config_get_string(n, &sock) < 0) {
                SNDERR("socket harus string");
                return -EINVAL;
            }
            continue;
        }
        SNDERR("Parameter tidak dikenal: %s", id);
        return -EINVAL;
    }
    if (stream != SND_PCM_STREAM_PLAYBACK) return -EINVAL; /* hanya output; mikrofon tetap lewat logika mic */

    ta_t *t = calloc(1, sizeof *t);
    if (!t) return -ENOMEM;
    t->sock = -1;
    snprintf(t->path, sizeof t->path, "%s", sock);
    t->tfd = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    if (t->tfd < 0) { free(t); return -errno; }

    t->io.version = SND_PCM_IOPLUG_VERSION;
    t->io.name = "Tiny Computer native audio";
    t->io.callback = &ta_callback;
    t->io.private_data = t;
    t->io.poll_fd = t->tfd;
    t->io.poll_events = POLLIN;
    t->io.mmap_rw = 0;

    int err = snd_pcm_ioplug_create(&t->io, name, stream, mode);
    if (err < 0) { close(t->tfd); free(t); return err; }

    static const unsigned access_list[] = { SND_PCM_ACCESS_RW_INTERLEAVED };
    static const unsigned format_list[] = { SND_PCM_FORMAT_S16_LE, SND_PCM_FORMAT_FLOAT_LE };
    if ((err = snd_pcm_ioplug_set_param_list(&t->io, SND_PCM_IOPLUG_HW_ACCESS, 1, access_list)) < 0 ||
        (err = snd_pcm_ioplug_set_param_list(&t->io, SND_PCM_IOPLUG_HW_FORMAT, 2, format_list)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_CHANNELS, 1, TA_MAX_CHANNELS)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_RATE, 8000, 96000)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_PERIOD_BYTES, 256, 128 * 1024)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_PERIODS, 2, 16)) < 0) {
        snd_pcm_ioplug_delete(&t->io);
        return err;
    }
    *pcmp = t->io.pcm;
    return 0;
}
SND_PCM_PLUGIN_SYMBOL(tinyaudio);

/* ======================================================================================================
 * tinymic: perangkat TANGKAP (mikrofon). Server Android (AAudio input) mengalirkan PCM mentah S16_LE mono 48 kHz ke tiap
 * klien yang tersambung ke soket mik; bila mik dimatikan di aplikasi, server mengirim keheningan sehingga game tidak
 * macet menunggu data. Konversi rate/channel/format ke permintaan aplikasi dikerjakan oleh plugin "plug" di atasnya.
 * Konfigurasi:  pcm.tiny_mic_raw { type tinymic  socket "/.../DM0" }   Env: TINYAUDIO_MIC_SOCKET menimpa jalur.
 * ==================================================================================================== */
#define TM_RATE 48000
#define TM_FRAME_BYTES 2
#define TM_RING_FRAMES (TM_RATE * 2)   /* 2 detik */

typedef struct {
    snd_pcm_ioplug_t io;
    char path[108];
    int sock;
    int tfd;
    uint8_t *ring;            /* TM_RING_FRAMES frame, FIFO bulat */
    uint64_t rcv;             /* total frame diterima sejak prepare (hw_ptr) */
    uint64_t rd;              /* total frame sudah diserahkan ke aplikasi */
    uint8_t partial[2];       /* byte sisa bila recv berhenti di tengah frame */
    int partial_n;
    int64_t last_try;
    int64_t sim_t;            /* ns terakhir keheningan simulasi dihasilkan */
    int running;
} tm_t;

static void tm_close_sock(tm_t *t)
{
    if (t->sock >= 0) { close(t->sock); t->sock = -1; }
}

static int tm_try_connect(tm_t *t)
{
    t->last_try = now_ns();
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return -1;
    struct sockaddr_un sa;
    memset(&sa, 0, sizeof sa);
    sa.sun_family = AF_UNIX;
    snprintf(sa.sun_path, sizeof sa.sun_path, "%s", t->path);
    if (connect(fd, (struct sockaddr *)&sa, sizeof sa) < 0) { close(fd); return -1; }
    t->sock = fd;
    return 0;
}

static void tm_put(tm_t *t, const uint8_t *src, size_t frames)
{
    for (size_t i = 0; i < frames; i++) {
        memcpy(t->ring + (size_t)((t->rcv + i) % TM_RING_FRAMES) * TM_FRAME_BYTES, src + i * TM_FRAME_BYTES, TM_FRAME_BYTES);
    }
    t->rcv += frames;
    if (t->rcv - t->rd > TM_RING_FRAMES) t->rd = t->rcv - TM_RING_FRAMES;   /* data terlama tertimpa */
}

/* Tarik semua data yang tersedia dari soket ke ring. Bila server hilang: sambung ulang tiap 500 ms dan sambil menunggu
 * hasilkan keheningan berjam waktu nyata supaya aplikasi tidak macet. */
static void tm_update(tm_t *t)
{
    if (!t->running) return;
    if (t->sock < 0) {
        if (now_ns() - t->last_try > RETRY_NS) tm_try_connect(t);
        if (t->sock < 0) {
            /* tanpa server: keheningan berjam waktu nyata (aplikasi tidak macet menunggu data mik) */
            int64_t now = now_ns();
            int64_t frames = (now - t->sim_t) * TM_RATE / 1000000000LL;
            if (frames > 0) {
                static const uint8_t zeros[2048] = {0};
                int64_t left = frames;
                while (left > 0) {
                    size_t n = left > (int64_t)(sizeof zeros / TM_FRAME_BYTES) ? sizeof zeros / TM_FRAME_BYTES : (size_t)left;
                    tm_put(t, zeros, n);
                    left -= (int64_t)n;
                }
                t->sim_t += frames * 1000000000LL / TM_RATE;
            }
        }
    }
    if (t->sock >= 0) {
        uint8_t buf[8192];
        for (;;) {
            ssize_t r = recv(t->sock, buf + t->partial_n, sizeof buf - t->partial_n, MSG_DONTWAIT);
            if (r > 0) {
                if (t->partial_n) { memcpy(buf, t->partial, (size_t)t->partial_n); }
                size_t total = (size_t)r + (size_t)t->partial_n;
                size_t frames = total / TM_FRAME_BYTES;
                t->partial_n = (int)(total % TM_FRAME_BYTES);
                if (t->partial_n) memcpy(t->partial, buf + frames * TM_FRAME_BYTES, (size_t)t->partial_n);
                tm_put(t, buf, frames);
                continue;
            }
            if (r == 0) { tm_close_sock(t); t->last_try = t->sim_t = now_ns(); }
            else if (errno == EINTR) continue;
            else if (errno != EAGAIN && errno != EWOULDBLOCK) { tm_close_sock(t); t->last_try = t->sim_t = now_ns(); }
            break;
        }
    }
}

static void tm_clear_timer(tm_t *t)
{
    uint64_t e;
    while (read(t->tfd, &e, sizeof e) > 0) {}
}

static snd_pcm_sframes_t tm_pointer(snd_pcm_ioplug_t *io)
{
    tm_t *t = io->private_data;
    tm_clear_timer(t);
    tm_update(t);
    return (snd_pcm_sframes_t)(t->rcv % io->buffer_size);
}

static snd_pcm_sframes_t tm_transfer(snd_pcm_ioplug_t *io, const snd_pcm_channel_area_t *areas,
                                     snd_pcm_uframes_t offset, snd_pcm_uframes_t size)
{
    tm_t *t = io->private_data;
    uint8_t *dst = (uint8_t *)areas->addr + (areas->first + areas->step * offset) / 8;
    for (snd_pcm_uframes_t i = 0; i < size; i++) {
        if (t->rd < t->rcv) {
            memcpy(dst + i * TM_FRAME_BYTES, t->ring + (size_t)(t->rd % TM_RING_FRAMES) * TM_FRAME_BYTES, TM_FRAME_BYTES);
            t->rd++;
        } else {
            memset(dst + i * TM_FRAME_BYTES, 0, TM_FRAME_BYTES);
            t->rd++;
            t->rcv++;      /* ALSA menjamin transfer <= avail; ini hanya pengaman agar rd tidak mendahului rcv */
        }
    }
    return (snd_pcm_sframes_t)size;
}

static int tm_prepare(snd_pcm_ioplug_t *io)
{
    tm_t *t = io->private_data;
    tm_close_sock(t);
    t->rcv = t->rd = 0;
    t->partial_n = 0;
    t->running = 0;
    tm_clear_timer(t);
    int64_t ns = (int64_t)io->period_size * 1000000000LL / TM_RATE / 4;
    if (ns < 1000000) ns = 1000000;
    if (ns > 10000000) ns = 10000000;
    struct itimerspec it = { .it_interval = { 0, (long)ns }, .it_value = { 0, (long)ns } };
    timerfd_settime(t->tfd, 0, &it, NULL);
    return 0;
}

static int tm_start(snd_pcm_ioplug_t *io)
{
    tm_t *t = io->private_data;
    t->running = 1;
    t->sim_t = now_ns();
    tm_try_connect(t);
    return 0;
}

static int tm_stop(snd_pcm_ioplug_t *io)
{
    tm_t *t = io->private_data;
    t->running = 0;
    tm_close_sock(t);
    return 0;
}

static int tm_close(snd_pcm_ioplug_t *io)
{
    tm_t *t = io->private_data;
    tm_close_sock(t);
    if (t->tfd >= 0) close(t->tfd);
    free(t->ring);
    free(t);
    return 0;
}

static const snd_pcm_ioplug_callback_t tm_callback = {
    .start = tm_start, .stop = tm_stop, .pointer = tm_pointer,
    .transfer = tm_transfer, .close = tm_close, .prepare = tm_prepare,
};

SND_PCM_PLUGIN_DEFINE_FUNC(tinymic)
{
    snd_config_iterator_t i, next;
    const char *sock = getenv("TINYAUDIO_MIC_SOCKET");
    if (!sock) sock = "/tmp/.tinymic";
    snd_config_for_each(i, next, conf) {
        snd_config_t *n = snd_config_iterator_entry(i);
        const char *id;
        if (snd_config_get_id(n, &id) < 0) continue;
        if (!strcmp(id, "comment") || !strcmp(id, "type") || !strcmp(id, "hint")) continue;
        if (!strcmp(id, "socket")) {
            if (!getenv("TINYAUDIO_MIC_SOCKET") && snd_config_get_string(n, &sock) < 0) {
                SNDERR("socket harus string");
                return -EINVAL;
            }
            continue;
        }
        SNDERR("Parameter tidak dikenal: %s", id);
        return -EINVAL;
    }
    if (stream != SND_PCM_STREAM_CAPTURE) return -EINVAL;

    tm_t *t = calloc(1, sizeof *t);
    if (!t) return -ENOMEM;
    t->ring = malloc((size_t)TM_RING_FRAMES * TM_FRAME_BYTES);
    t->sock = -1;
    snprintf(t->path, sizeof t->path, "%s", sock);
    t->tfd = timerfd_create(CLOCK_MONOTONIC, TFD_NONBLOCK | TFD_CLOEXEC);
    if (!t->ring || t->tfd < 0) { if (t->tfd >= 0) close(t->tfd); free(t->ring); free(t); return -ENOMEM; }

    t->io.version = SND_PCM_IOPLUG_VERSION;
    t->io.name = "Tiny Computer Android microphone";
    t->io.callback = &tm_callback;
    t->io.private_data = t;
    t->io.poll_fd = t->tfd;
    t->io.poll_events = POLLIN;
    t->io.mmap_rw = 0;

    int err = snd_pcm_ioplug_create(&t->io, name, stream, mode);
    if (err < 0) { close(t->tfd); free(t->ring); free(t); return err; }

    /* MMAP_INTERLEAVED wajib ikut didaftarkan: plug (konversi rate/channel/format) memasang lapisan konversi yang meminta
     * akses mmap ke slave. Bila hanya RW_INTERLEAVED, snd_pcm_hw_params() selalu gagal -EINVAL untuk format yang minta
     * konversi (mis. float/stereo/44,1 kHz dari Wine/Audacity), sehingga perangkat mik tampil tetapi tidak bisa dibuka.
     * mmap_rw tetap 0: data mengalir lewat callback transfer. */
    static const unsigned access_list[] = { SND_PCM_ACCESS_MMAP_INTERLEAVED, SND_PCM_ACCESS_RW_INTERLEAVED };
    static const unsigned format_list[] = { SND_PCM_FORMAT_S16_LE };
    if ((err = snd_pcm_ioplug_set_param_list(&t->io, SND_PCM_IOPLUG_HW_ACCESS, 2, access_list)) < 0 ||
        (err = snd_pcm_ioplug_set_param_list(&t->io, SND_PCM_IOPLUG_HW_FORMAT, 1, format_list)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_CHANNELS, 1, 1)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_RATE, TM_RATE, TM_RATE)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_PERIOD_BYTES, 256, 64 * 1024)) < 0 ||
        (err = snd_pcm_ioplug_set_param_minmax(&t->io, SND_PCM_IOPLUG_HW_PERIODS, 2, 16)) < 0) {
        snd_pcm_ioplug_delete(&t->io);
        return err;
    }
    *pcmp = t->io.pcm;
    return 0;
}
SND_PCM_PLUGIN_SYMBOL(tinymic);

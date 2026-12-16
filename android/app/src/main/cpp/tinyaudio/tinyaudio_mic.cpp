// Mikrofon tinyaudio: AAudio input (48 kHz mono S16) -> soket unix -> plugin ALSA "tinymic" di dalam Wine.
// Tambahan: monitor realtime (loopback mik -> speaker lewat stream AAudio output tersendiri).
//
//  AAudio input callback --ring mik--> thread pump --send()--> klien Wine (plugin tinymic)
//                                           \--ring monitor--> AAudio output callback (monitor)
// Selama mik dimatikan tetapi ada klien Wine yang tersambung, pump mengirim keheningan berjam waktu nyata supaya game yang
// menunggu data mik tidak macet.
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/un.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <ctime>
#include <mutex>
#include <string>
#include <vector>

#define TAG "TinyAudioMic"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

namespace {

constexpr int kRate = 48000;
constexpr uint32_t kRingFrames = 1u << 16;          // 65536 frame (~1,36 dtk), pangkat dua

// Ring SPSC tanpa lock untuk sampel S16 mono.
struct Ring {
    std::atomic<uint64_t> w{0}, r{0};
    int16_t buf[kRingFrames];
    void clear() { r.store(w.load(std::memory_order_acquire), std::memory_order_release); }
    uint32_t size() const { return (uint32_t)(w.load(std::memory_order_acquire) - r.load(std::memory_order_acquire)); }
    void push(const int16_t *src, uint32_t n) {            // hanya produsen
        uint64_t wp = w.load(std::memory_order_relaxed);
        for (uint32_t i = 0; i < n; i++) buf[(wp + i) & (kRingFrames - 1)] = src[i];
        w.store(wp + n, std::memory_order_release);
    }
    uint32_t pop(int16_t *dst, uint32_t n) {                // hanya konsumen
        uint64_t rp = r.load(std::memory_order_relaxed);
        uint64_t avail = w.load(std::memory_order_acquire) - rp;
        if (avail > kRingFrames) { rp = w.load(std::memory_order_acquire) - kRingFrames; avail = kRingFrames; } // terlalu lambat: lompat
        uint32_t k = (uint32_t)std::min<uint64_t>(avail, n);
        for (uint32_t i = 0; i < k; i++) dst[i] = buf[(rp + i) & (kRingFrames - 1)];
        r.store(rp + k, std::memory_order_release);
        return k;
    }
    void drop_to(uint32_t keep) {                           // konsumen: buang yang lama, sisakan [keep] frame terbaru
        uint64_t wp = w.load(std::memory_order_acquire), rp = r.load(std::memory_order_relaxed);
        if (wp - rp > keep) r.store(wp - keep, std::memory_order_release);
    }
};

Ring g_micRing, g_monRing;

std::mutex g_ctl;                         // melindungi pembukaan/penutupan stream
AAudioStream *g_in = nullptr, *g_out = nullptr;
std::atomic<bool> g_inDead{false}, g_outDead{false};
std::atomic<bool> g_micOn{false}, g_monOn{false};

std::atomic<bool> g_run{false};
pthread_t g_thread;
int g_listen = -1;
std::string g_path;
std::atomic<int> g_clients{0};

int64_t nowNs() {
    timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

aaudio_data_callback_result_t inCb(AAudioStream *, void *, void *data, int32_t frames) {
    g_micRing.push((const int16_t *)data, (uint32_t)frames);
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

aaudio_data_callback_result_t outCb(AAudioStream *, void *, void *data, int32_t frames) {
    int16_t *o = (int16_t *)data;
    uint32_t got = g_monRing.pop(o, (uint32_t)frames);
    if (got < (uint32_t)frames) memset(o + got, 0, ((uint32_t)frames - got) * sizeof(int16_t));
    return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

void inErr(AAudioStream *, void *, aaudio_result_t) { g_inDead = true; }
void outErr(AAudioStream *, void *, aaudio_result_t) { g_outDead = true; }

void closeStream(AAudioStream *&s) {
    if (!s) return;
    AAudioStream_requestStop(s);
    AAudioStream_close(s);
    s = nullptr;
}

bool openIn() {                           // g_ctl terkunci
    closeStream(g_in);
    AAudioStreamBuilder *b = nullptr;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_INPUT);
    AAudioStreamBuilder_setSampleRate(b, kRate);
    AAudioStreamBuilder_setChannelCount(b, 1);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
#if __ANDROID_API__ >= 28
    AAudioStreamBuilder_setInputPreset(b, AAUDIO_INPUT_PRESET_GENERIC);   // tanpa AGC/echo-cancel supaya monitor tidak "pumping"
#endif
    AAudioStreamBuilder_setDataCallback(b, inCb, nullptr);
    AAudioStreamBuilder_setErrorCallback(b, inErr, nullptr);
    aaudio_result_t r = AAudioStreamBuilder_openStream(b, &g_in);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) { LOGE("buka AAudio input gagal: %s (izin RECORD_AUDIO?)", AAudio_convertResultToText(r)); g_in = nullptr; return false; }
    g_inDead = false;
    g_micRing.clear();
    r = AAudioStream_requestStart(g_in);
    if (r != AAUDIO_OK) { LOGE("start AAudio input gagal: %s", AAudio_convertResultToText(r)); closeStream(g_in); return false; }
    LOGI("mik aktif (rate %d, burst %d frame)", AAudioStream_getSampleRate(g_in), AAudioStream_getFramesPerBurst(g_in));
    return true;
}

bool openOut() {                          // g_ctl terkunci
    closeStream(g_out);
    AAudioStreamBuilder *b = nullptr;
    if (AAudio_createStreamBuilder(&b) != AAUDIO_OK) return false;
    AAudioStreamBuilder_setDirection(b, AAUDIO_DIRECTION_OUTPUT);
    AAudioStreamBuilder_setSampleRate(b, kRate);
    AAudioStreamBuilder_setChannelCount(b, 1);
    AAudioStreamBuilder_setFormat(b, AAUDIO_FORMAT_PCM_I16);
    AAudioStreamBuilder_setPerformanceMode(b, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
    AAudioStreamBuilder_setSharingMode(b, AAUDIO_SHARING_MODE_SHARED);
    AAudioStreamBuilder_setUsage(b, AAUDIO_USAGE_GAME);
    AAudioStreamBuilder_setDataCallback(b, outCb, nullptr);
    AAudioStreamBuilder_setErrorCallback(b, outErr, nullptr);
    aaudio_result_t r = AAudioStreamBuilder_openStream(b, &g_out);
    AAudioStreamBuilder_delete(b);
    if (r != AAUDIO_OK) { LOGE("buka AAudio monitor gagal: %s", AAudio_convertResultToText(r)); g_out = nullptr; return false; }
    g_outDead = false;
    g_monRing.clear();
    AAudioStream_setBufferSizeInFrames(g_out, AAudioStream_getFramesPerBurst(g_out) * 2);
    r = AAudioStream_requestStart(g_out);
    if (r != AAUDIO_OK) { LOGE("start AAudio monitor gagal: %s", AAudio_convertResultToText(r)); closeStream(g_out); return false; }
    LOGI("monitor mik aktif");
    return true;
}

void *pumpThread(void *) {
    std::vector<int> clients;
    std::vector<int16_t> chunk(8192);
    int64_t silenceT = nowNs();
    int64_t lastReopen = 0;
    while (g_run.load()) {
        pollfd pf = { g_listen, POLLIN, 0 };
        poll(&pf, 1, 8);
        if (pf.revents & POLLIN) {
            for (;;) {
                int fd = accept4(g_listen, nullptr, nullptr, SOCK_CLOEXEC | SOCK_NONBLOCK);
                if (fd < 0) break;
                int sz = 64 * 1024;
                setsockopt(fd, SOL_SOCKET, SO_SNDBUF, &sz, sizeof sz);
                clients.push_back(fd);
                LOGI("klien mik tersambung (%zu)", clients.size());
            }
        }
        g_clients = (int)clients.size();

        // stream yang mati (rute audio berubah, dst.) dibuka ulang paling cepat tiap 1 dtk
        int64_t now = nowNs();
        if (now - lastReopen > 1000000000LL) {
            std::lock_guard<std::mutex> lk(g_ctl);
            if (g_micOn && (g_inDead || !g_in)) { lastReopen = now; openIn(); }
            if (g_monOn && (g_outDead || !g_out)) { lastReopen = now; openOut(); }
        }

        uint32_t n = 0;
        bool real = false;
        if (g_micOn.load() && g_in) {
            n = g_micRing.pop(chunk.data(), (uint32_t)chunk.size());
            real = true;
            silenceT = now;
        } else {
            // keheningan 48 kHz berjam waktu nyata
            int64_t frames = (now - silenceT) * kRate / 1000000000LL;
            if (frames > 0) {
                n = (uint32_t)std::min<int64_t>(frames, (int64_t)chunk.size());
                memset(chunk.data(), 0, n * sizeof(int16_t));
                silenceT += (int64_t)n * 1000000000LL / kRate;
            }
        }
        if (n == 0) continue;

        if (real && g_monOn.load() && g_out) {
            g_monRing.push(chunk.data(), n);
            // jaga latensi monitor <= ~60 ms: konsumen (callback) tertinggal -> buang yang lama
            if (g_monRing.size() > kRate * 60 / 1000) g_monRing.drop_to(kRate * 20 / 1000);
        }

        for (size_t i = 0; i < clients.size();) {
            ssize_t r = send(clients[i], chunk.data(), n * sizeof(int16_t), MSG_NOSIGNAL | MSG_DONTWAIT);
            if (r < 0 && errno != EAGAIN && errno != EWOULDBLOCK && errno != EINTR) {
                close(clients[i]);
                clients.erase(clients.begin() + (long)i);
                LOGI("klien mik putus (%zu)", clients.size());
                continue;
            }
            i++;                         // EAGAIN / kirim sebagian: klien lambat, potongan ini dilewati
        }
    }
    for (int fd : clients) close(fd);
    g_clients = 0;
    return nullptr;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_tiny_1computer_core_TinyAudio_nativeMicStart(JNIEnv *env, jobject, jstring path) {
    if (g_run.load()) return JNI_TRUE;
    signal(SIGPIPE, SIG_IGN);
    const char *p = env->GetStringUTFChars(path, nullptr);
    if (!p) return JNI_FALSE;
    g_path = p;
    env->ReleaseStringUTFChars(path, p);
    if (g_path.size() >= sizeof(sockaddr_un::sun_path)) return JNI_FALSE;

    unlink(g_path.c_str());
    g_listen = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (g_listen < 0) return JNI_FALSE;
    sockaddr_un sa;
    memset(&sa, 0, sizeof sa);
    sa.sun_family = AF_UNIX;
    strncpy(sa.sun_path, g_path.c_str(), sizeof(sa.sun_path) - 1);
    if (bind(g_listen, (sockaddr *)&sa, sizeof sa) < 0 || listen(g_listen, 4) < 0) {
        LOGE("bind/listen %s gagal: %s", g_path.c_str(), strerror(errno));
        close(g_listen); g_listen = -1;
        return JNI_FALSE;
    }
    chmod(g_path.c_str(), 0666);
    g_run = true;
    if (pthread_create(&g_thread, nullptr, pumpThread, nullptr) != 0) {
        g_run = false;
        close(g_listen); g_listen = -1;
        unlink(g_path.c_str());
        return JNI_FALSE;
    }
    LOGI("server mik aktif di %s", g_path.c_str());
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_tiny_1computer_core_TinyAudio_nativeMicStop(JNIEnv *, jobject) {
    if (!g_run.exchange(false)) return;
    pthread_join(g_thread, nullptr);
    {
        std::lock_guard<std::mutex> lk(g_ctl);
        g_micOn = false; g_monOn = false;
        closeStream(g_in);
        closeStream(g_out);
    }
    if (g_listen >= 0) { close(g_listen); g_listen = -1; }
    unlink(g_path.c_str());
}

// Hidupkan/matikan perekam Android. false bila AAudio input gagal dibuka (mis. izin RECORD_AUDIO belum diberikan).
extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_tiny_1computer_core_TinyAudio_nativeMicSetEnabled(JNIEnv *, jobject, jboolean on) {
    std::lock_guard<std::mutex> lk(g_ctl);
    if (on) {
        if (!g_run.load()) return JNI_FALSE;
        if (!openIn()) { g_micOn = false; return JNI_FALSE; }
        g_micOn = true;
        return JNI_TRUE;
    }
    g_micOn = false;
    g_monOn = false;
    closeStream(g_in);
    closeStream(g_out);
    return JNI_TRUE;
}

// Monitor realtime; hanya berarti saat mik hidup.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_tiny_1computer_core_TinyAudio_nativeMicSetMonitor(JNIEnv *, jobject, jboolean on) {
    std::lock_guard<std::mutex> lk(g_ctl);
    if (on) {
        if (!g_micOn.load()) return JNI_FALSE;
        if (!openOut()) { g_monOn = false; return JNI_FALSE; }
        g_monOn = true;
        return JNI_TRUE;
    }
    g_monOn = false;
    closeStream(g_out);
    return JNI_TRUE;
}

// [klien Wine tersambung, mik hidup, monitor hidup]
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_example_tiny_1computer_core_TinyAudio_nativeMicStats(JNIEnv *env, jobject) {
    jlong v[3] = { g_clients.load(), g_micOn.load() ? 1 : 0, g_monOn.load() ? 1 : 0 };
    jlongArray a = env->NewLongArray(3);
    env->SetLongArrayRegion(a, 0, 3, v);
    return a;
}

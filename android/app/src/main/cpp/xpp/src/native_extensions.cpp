#include "core/trace.h"
#include <atomic>
#include "native_screen.h"
#include "base/fd.h"
#include "core/extension.h"
#include "core/pixmap.h"
#include "core/window.h"
#include "core/xclient.h"
#include "core/xclient_dispatch.h"
#include "core/xserver.h"
#include <X11/extensions/dri3proto.h>
#include <X11/extensions/presentproto.h>
#include <X11/extensions/syncproto.h>
#include "native_drawable.h"
#include <sys/socket.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cerrno>

namespace xorg {
XClient::BufferImport::~BufferImport() {
    if (worker.joinable()) {
        if (!done.load(std::memory_order_acquire)) shutdown(transfer.Handle(), SHUT_RDWR);
        worker.join();
    }
    if (buffer) AHardwareBuffer_release(buffer);
}
void XClient::FinishDRI3Import() {
    auto import = std::move(pendingImport);
    import->worker.join();
    try {
        if (!import->buffer) throw BadMatchError();
        if (GetResource(import->pixmap)) throw BadIdChoiceError(import->pixmap);
        auto p = std::make_shared<Pixmap>(server.GetScreen(), import->pixmap,
                                        import->width, import->height, import->buffer);
        AddResource(p);
        auto& screen = static_cast<NativeScreen&>(server.GetScreen());
        if (screen.DiagnosticsEnabled()) screen.RecordDri3Import();
    } catch (const XRequestError& e) {
        xError error{};
        error.type = X_Error; error.errorCode = e.code; error.sequenceNumber = import->sequence;
        error.resourceID = e.data; error.majorCode = import->opcode; error.minorCode = import->minor;
        WriteImmediately(&error, sizeof(error));
    }
}
// Salin isi memfd klien ke drawable CPU pixmap. pread (bukan mmap): klien yang memotong berkas hanya menghasilkan bacaan pendek,
// tidak SIGBUS di thread server. Dipanggil saat import dan pada setiap PresentPixmap (klien menulis ulang buffer yang sama).
static void SyncForeignPixmap(Pixmap& pm) {
    ForeignBuffer* fb = pm.foreign.get();
    auto* nd = static_cast<NativeDrawable*>(pm.GetDrawable());
    if (!fb || fb->fd < 0 || !nd) return;
    const size_t rowBytes = size_t(pm.width) * 4;
    auto* dst = static_cast<u8*>(nd->WritableMap());
    const size_t dstStride = nd->GetStride();
    auto readFull = [&](u8* out, size_t len, off_t off) {
        size_t done = 0;
        while (done < len) {
            const ssize_t n = pread(fb->fd, out + done, len - done, off + off_t(done));
            if (n < 0) { if (errno == EINTR) continue; return; }
            if (n == 0) return;
            done += size_t(n);
        }
    };
    if (fb->stride == rowBytes && dstStride == rowBytes) readFull(dst, rowBytes * pm.height, off_t(fb->offset));
    else for (u32 row = 0; row < pm.height; ++row)
        readFull(dst + size_t(row) * dstStride, rowBytes, off_t(fb->offset) + off_t(u64(row) * fb->stride));
    if (pm.depth == 24) {
        // depth 24: alpha tidak berarti (klien GL menulis BGRX/alpha 0); jadikan opaque seperti CopyAreaFrom 24 -> 32.
        for (u32 row = 0; row < pm.height; ++row) {
            auto* px = reinterpret_cast<u32*>(dst + size_t(row) * dstStride);
            for (u32 i = 0; i < pm.width; ++i) px[i] |= 0xff000000u;
        }
    }
}

void XClient::ProcDRI3() {
    auto* req = GetRequestData<xReq>();
    switch (req->data) {
    case X_DRI3QueryVersion: {
        CHECK_REQUEST_SIZE_STRICT(xDRI3QueryVersionReq);
        xDRI3QueryVersionReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        reply.majorVersion = 1; reply.minorVersion = 2;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_DRI3Open: {
        CHECK_REQUEST_SIZE_STRICT(xDRI3OpenReq);
        const u32 id = GetRequestData<xDRI3OpenReq>()->drawable;
        // Mesa may ask to open a core drawable or the GLX drawable wrapper.
        if (!GetDrawable(id) && !ResolveGLXDrawable(id)) throw BadDrawableError(id);
        // Android transport uses an AHB handle socket, no DRM render node.
        xDRI3OpenReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case xDRI3GetSupportedModifiers: {
        CHECK_REQUEST_SIZE_STRICT(xDRI3GetSupportedModifiersReq);
        xDRI3GetSupportedModifiersReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_DRI3PixmapFromBuffer:
    case xDRI3PixmapFromBuffers: {
        u32 pixmap{}, drawable{}, strideBytes{}, offsetBytes{}; u16 width{}, height{}; u8 depth{}, bpp{};
        if (req->data == X_DRI3PixmapFromBuffer) {
            CHECK_REQUEST_SIZE_STRICT(xDRI3PixmapFromBufferReq);
            auto* r = GetRequestData<xDRI3PixmapFromBufferReq>();
            pixmap = r->pixmap; drawable = r->drawable; width = r->width; height = r->height; depth = r->depth;
            strideBytes = r->stride; bpp = r->bpp;
        } else {
            CHECK_REQUEST_SIZE_STRICT(xDRI3PixmapFromBuffersReq);
            auto* r = GetRequestData<xDRI3PixmapFromBuffersReq>();
            if (r->num_buffers != 1) throw BadMatchError();
            pixmap = r->pixmap; drawable = r->window; width = r->width; height = r->height; depth = r->depth;
            strideBytes = r->stride0; offsetBytes = r->offset0; bpp = r->bpp;
        }
        base::ScopedFD transfer(ConsumeRequestFd());
        if (!GetDrawable(drawable) && !ResolveGLXDrawable(drawable))
            throw BadDrawableError(drawable);
        CheckResourceID(pixmap);
        if (GetResource(pixmap)) throw BadIdChoiceError(pixmap);
        if (!width || !height || (depth != 24 && depth != 32)) {
            if (static_cast<NativeScreen&>(server.GetScreen()).DiagnosticsEnabled())
                LOGE("DRI3 invalid pixmap format: drawable={} pixmap={} size={}x{} depth={}",
                     drawable, pixmap, width, height, static_cast<int>(depth));
            throw BadMatchError();
        }
        // Guest glibc (libGL Freedreno xlib, tanpa gralloc): fd-nya memfd (berkas biasa), bukan soket AHardwareBuffer.
        // Disalin dengan pread ke pixmap CPU; tidak ada thread/handshake sehingga pixmap langsung siap dipakai Present.
        struct stat st{};
        if (transfer.Handle() < 0 || fstat(transfer.Handle(), &st) != 0) throw BadMatchError();
        if (!S_ISSOCK(st.st_mode)) {
            const u64 rowBytes = u64(width) * 4;
            const u64 need = u64(offsetBytes) + u64(strideBytes) * height;
            if (!S_ISREG(st.st_mode) || bpp != 32 || (strideBytes & 3) || strideBytes < rowBytes ||
                need > (u64(256) << 20) || u64(st.st_size) < need) {
                if (static_cast<NativeScreen&>(server.GetScreen()).DiagnosticsEnabled())
                    LOGE("DRI3 memfd ditolak: pixmap={} {}x{} depth={} bpp={} stride={} offset={} size={} reg={}",
                         pixmap, width, height, static_cast<int>(depth), static_cast<int>(bpp), strideBytes, offsetBytes,
                         static_cast<u64>(st.st_size), S_ISREG(st.st_mode) ? 1 : 0);
                throw BadMatchError();
            }
            auto p = std::make_shared<Pixmap>(server.GetScreen(), pixmap, width, height, depth);
            p->foreign = std::make_shared<ForeignBuffer>();
            p->foreign->fd = transfer.Release();
            p->foreign->stride = strideBytes; p->foreign->offset = offsetBytes;
            SyncForeignPixmap(*p);
            AddResource(p);
            return;
        }
        // Only this client's request stream is suspended. Transport I/O must
        // not hold XServer::Lock or stall input and unrelated X11 clients.
        auto import = std::make_unique<BufferImport>();
        import->transfer.Reset(transfer.Release());
        import->pixmap = pixmap; import->width = width; import->height = height;
        import->sequence = sequence; import->opcode = req->reqType; import->minor = req->data;
        auto* work = import.get();
        work->worker = std::thread([work, server = &server] {
            // A broken producer must not retain a worker indefinitely. Client
            // destruction also shuts down the socket before joining this thread.
            timeval timeout{5, 0};
            setsockopt(work->transfer.Handle(), SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));
            setsockopt(work->transfer.Handle(), SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout));
            const u8 ready = 1;
            ssize_t sent;
            do { sent = send(work->transfer.Handle(), &ready, 1, MSG_NOSIGNAL); }
            while (sent < 0 && errno == EINTR);
            int received = -1;
            try {
                if (sent == 1) received = AHardwareBuffer_recvHandleFromUnixSocket(work->transfer.Handle(), &work->buffer);
            } catch (...) { /* Report transport/allocation failure on the X11 thread. */ }
            if (received != 0) {
                if (work->buffer) AHardwareBuffer_release(work->buffer);
                work->buffer = nullptr;
            }
            work->done.store(true, std::memory_order_release);
            server->NotifyScreen();
        });
        pendingImport = std::move(import);
        return;
    }
    default: throw BadRequestError();
    }
}
void XClient::ProcPresent() {
    auto& screen = static_cast<NativeScreen&>(server.GetScreen());
    auto* req = GetRequestData<xReq>();
    switch (req->data) {
    case X_PresentQueryVersion: {
        CHECK_REQUEST_SIZE_STRICT(xPresentQueryVersionReq);
        xPresentQueryVersionReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        // Match Java PresentExtension (1.2): Mesa GLX/Zink requires the
        // advertised Present minor version >= 2 alongside DRI3 1.2 before
        // enabling its X11/Kopper path. No DRM modifiers are fabricated.
        reply.majorVersion = 1; reply.minorVersion = 2;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_PresentQueryCapabilities: {
        CHECK_REQUEST_SIZE_STRICT(xPresentQueryCapabilitiesReq);
        xPresentQueryCapabilitiesReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        // No ASYNC or explicit GPU fence capability is advertised.
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_PresentSelectInput: {
        CHECK_REQUEST_SIZE_STRICT(xPresentSelectInputReq);
        auto* r = GetRequestData<xPresentSelectInputReq>();
        if (!GetResourceAs<Window>(r->window)) throw BadWindowError(r->window);
        auto* existing = GetResource(r->eid);
        if (existing) {
            if (existing->GetType() != XResourceType::PresentSubscription ||
                existing->As<Subscription>()->client != this) throw BadIdChoiceError(r->eid);
            if (existing->As<Subscription>()->window != r->window) throw BadMatchError();
            existing->As<Subscription>()->mask = r->eventMask;
            screen.Subscribe(std::static_pointer_cast<Subscription>(ShareResource(r->eid)));
            return;
        }
        CheckResourceID(r->eid);
        auto sub = std::make_shared<Subscription>(r->eid, this, r->window, r->eventMask);
        AddResource(sub); screen.Subscribe(std::move(sub)); return;
    }
    case X_PresentPixmap: {
        CHECK_REQUEST_SIZE(xPresentPixmapReq);
        auto* r = GetRequestData<xPresentPixmapReq>();
        auto* window = GetResourceAs<Window>(r->window);
        auto* pixmap = GetResourceAs<Pixmap>(r->pixmap);
        if (!window) throw BadWindowError(r->window);
        if (!pixmap) throw BadPixmapError(r->pixmap);
        for (u32 id : {r->wait_fence, r->idle_fence}) {
            auto* f = GetResource(id);
            if (id && (!f || f->GetType() != XResourceType::Fence)) throw BadValueError(id);
        }
        {
            static std::atomic<unsigned> presentCount{0};
            const unsigned n = ++presentCount;
            if (n <= 40)
                Trace("PresentPixmap#%u win=0x%x pixmap=0x%x serial=%u", n, unsigned(r->window), unsigned(r->pixmap),
                      unsigned(r->serial));
        }
        // Pixmap dari memfd klien: ambil isi terbaru sebelum adegan mengambil snapshot drawable. Salinan sudah selesai di sini,
        // jadi buffer klien langsung bebas (idle fence tetap dipicu oleh jalur Present yang sama).
        if (pixmap->foreign) SyncForeignPixmap(*pixmap);
        auto ticket = std::make_shared<PresentTicket>();
        ticket->window = r->window; ticket->pixmap = r->pixmap; ticket->serial = r->serial;
        ticket->waitFence = r->wait_fence; ticket->idleFence = r->idle_fence; ticket->opcode = req->reqType;
        ticket->x = r->x_off; ticket->y = r->y_off;
        ticket->drawable = std::static_pointer_cast<NativeDrawable>(pixmap->SharedDrawable());
        screen.Present(std::move(ticket)); return;
    }
    default: throw BadRequestError();
    }
}
void XClient::ProcSync() {
    auto* req = GetRequestData<xReq>();
    auto get = [&](u32 id) {
        auto* r = GetResource(id);
        if (!r || r->GetType() != XResourceType::Fence) throw BadValueError(id);
        return r->As<NativeFence>();
    };
    auto* syncExt = server.GetExtensionManager().FindExtension("SYNC");
    auto syncError = [&](u8 offset, u32 id) { return XRequestError(syncExt->error_base + offset, id); };
    auto i64 = [](int32_t hi, u32 lo) -> int64_t { return static_cast<int64_t>((static_cast<uint64_t>(static_cast<uint32_t>(hi)) << 32) | lo); };
    auto counter = [&](u32 id) {
        auto* r = GetResource(id);
        if (!r || r->GetType() != XResourceType::SyncCounter) throw syncError(0, id);
        return r->As<NativeSyncCounter>();
    };
    auto alarm = [&](u32 id) {
        auto* r = GetResource(id);
        if (!r || r->GetType() != XResourceType::SyncAlarm) throw syncError(1, id);
        return r->As<NativeSyncAlarm>();
    };
    // nilai atribut alarm mengikuti bit valueMask berurutan: counter, value-type, value(8), test-type, delta(8), events
    auto applyAlarm = [&](NativeSyncAlarm& a, u32 mask, size_t offset) {
        if (mask & ~0x3fu) throw BadValueError(mask);
        auto u32At = [&](size_t& o) { if (o + 4 > request_size) throw BadLengthError(); u32 v; memcpy(&v, request_buffer.data() + o, 4); o += 4; return v; };
        for (u32 bit = 0; bit < 6; ++bit) {
            if (!(mask & (1u << bit))) continue;
            switch (bit) {
            case 0: a.counter = u32At(offset); break;
            case 1: a.valueType = u32At(offset); if (a.valueType > 1) throw BadValueError(a.valueType); break;
            case 2: { u32 hi = u32At(offset), lo = u32At(offset); a.waitValue = i64(static_cast<int32_t>(hi), lo); break; }
            case 3: a.testType = u32At(offset); if (a.testType > 3) throw BadValueError(a.testType); break;
            case 4: { u32 hi = u32At(offset), lo = u32At(offset); a.delta = i64(static_cast<int32_t>(hi), lo); break; }
            case 5: a.events = u32At(offset) != 0; break;
            }
        }
        if (offset != request_size) throw BadLengthError();
        a.state = a.counter ? 0 : 1; // Active / Inactive
    };
    switch (req->data) {
    case X_SyncInitialize: {
        CHECK_REQUEST_SIZE_STRICT(xSyncInitializeReq);
        xSyncInitializeReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        reply.majorVersion = 3; reply.minorVersion = 1;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_SyncCreateCounter: {
        CHECK_REQUEST_SIZE_STRICT(xSyncCreateCounterReq);
        auto* r = GetRequestData<xSyncCreateCounterReq>();
        CheckResourceID(r->cid);
        if (GetResource(r->cid)) throw BadIdChoiceError(r->cid);
        AddResource(std::make_shared<NativeSyncCounter>(r->cid, i64(r->initial_value_hi, r->initial_value_lo))); return;
    }
    case X_SyncSetCounter: {
        CHECK_REQUEST_SIZE_STRICT(xSyncSetCounterReq);
        auto* r = GetRequestData<xSyncSetCounterReq>();
        counter(r->cid)->value = i64(r->value_hi, r->value_lo); return;
    }
    case X_SyncChangeCounter: {
        CHECK_REQUEST_SIZE_STRICT(xSyncChangeCounterReq);
        auto* r = GetRequestData<xSyncChangeCounterReq>();
        auto* c = counter(r->cid);
        int64_t value{};
        if (__builtin_add_overflow(c->value, i64(r->value_hi, r->value_lo), &value)) throw BadValueError(r->value_lo);
        c->value = value; return;
    }
    case X_SyncQueryCounter: {
        CHECK_REQUEST_SIZE_STRICT(xSyncQueryCounterReq);
        auto* c = counter(GetRequestData<xSyncQueryCounterReq>()->counter);
        xSyncQueryCounterReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        reply.value_hi = static_cast<int32_t>(c->value >> 32); reply.value_lo = static_cast<u32>(c->value & 0xffffffffu);
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_SyncDestroyCounter: {
        CHECK_REQUEST_SIZE_STRICT(xSyncDestroyCounterReq);
        u32 id = GetRequestData<xSyncDestroyCounterReq>()->counter;
        counter(id); RemoveResource(id); return;
    }
    case X_SyncAwait: {
        // 4 byte header + n * sizeof(xSyncWaitCondition) (28 byte). Klien tidak diblokir: tanpa AlarmNotify/penjadwalan
        // counter, menunggu tidak akan pernah selesai.
        if (request_size < 4 || (request_size - 4) % 28) throw BadLengthError();
        for (size_t offset = 4; offset < request_size; offset += 28) {
            u32 id; memcpy(&id, request_buffer.data() + offset, 4);
            counter(id);
        }
        return;
    }
    case X_SyncCreateAlarm: {
        if (request_size < sizeof(xSyncCreateAlarmReq)) throw BadLengthError();
        auto* r = GetRequestData<xSyncCreateAlarmReq>();
        CheckResourceID(r->id);
        if (GetResource(r->id)) throw BadIdChoiceError(r->id);
        auto alarm = std::make_shared<NativeSyncAlarm>(r->id);
        applyAlarm(*alarm, r->valueMask, sizeof(xSyncCreateAlarmReq));
        AddResource(alarm); return;
    }
    case X_SyncChangeAlarm: {
        if (request_size < sizeof(xSyncChangeAlarmReq)) throw BadLengthError();
        auto* r = GetRequestData<xSyncChangeAlarmReq>();
        applyAlarm(*alarm(r->alarm), r->valueMask, sizeof(xSyncChangeAlarmReq)); return;
    }
    case X_SyncQueryAlarm: {
        CHECK_REQUEST_SIZE_STRICT(xSyncQueryAlarmReq);
        auto* a = alarm(GetRequestData<xSyncQueryAlarmReq>()->alarm);
        xSyncQueryAlarmReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        reply.length = (sizeof(reply) - 32) / 4;
        reply.counter = a->counter; reply.value_type = a->valueType; reply.test_type = a->testType;
        reply.wait_value_hi = static_cast<int32_t>(a->waitValue >> 32); reply.wait_value_lo = static_cast<u32>(a->waitValue & 0xffffffffu);
        reply.delta_hi = static_cast<int32_t>(a->delta >> 32); reply.delta_lo = static_cast<u32>(a->delta & 0xffffffffu);
        reply.events = a->events; reply.state = a->state;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_SyncDestroyAlarm: {
        CHECK_REQUEST_SIZE_STRICT(xSyncDestroyAlarmReq);
        u32 id = GetRequestData<xSyncDestroyAlarmReq>()->alarm;
        alarm(id); RemoveResource(id); return;
    }
    case X_SyncSetPriority: return;
    case X_SyncGetPriority: {
        xSyncGetPriorityReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_SyncListSystemCounters: {
        xSyncListSystemCountersReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
        WriteImmediately(&reply, sizeof(reply)); return;
    }
    case X_SyncCreateFence: {
        CHECK_REQUEST_SIZE_STRICT(xSyncCreateFenceReq);
        auto* r = GetRequestData<xSyncCreateFenceReq>();
        if (!GetDrawable(r->d)) throw BadDrawableError(r->d);
        CheckResourceID(r->fid);
        if (GetResource(r->fid)) throw BadIdChoiceError(r->fid);
        AddResource(std::make_shared<NativeFence>(r->fid, r->initially_triggered)); return;
    }
    case X_SyncTriggerFence:
    case X_SyncResetFence:
    case X_SyncDestroyFence:
    case X_SyncQueryFence: {
        CHECK_REQUEST_SIZE_STRICT(xSyncTriggerFenceReq);
        u32 id = GetRequestData<xSyncTriggerFenceReq>()->fid;
        auto* f = get(id);
        if (req->data == X_SyncDestroyFence) RemoveResource(id);
        else if (req->data == X_SyncQueryFence) {
            xSyncQueryFenceReply reply{}; reply.type = X_Reply; reply.sequenceNumber = sequence;
            reply.triggered = f->triggered; WriteImmediately(&reply, sizeof(reply));
        } else {
            const bool triggered = req->data == X_SyncTriggerFence;
            const bool changed = f->triggered != triggered;
            f->triggered = triggered;
            if (changed && triggered) static_cast<NativeScreen&>(server.GetScreen()).FenceSignaled();
        }
        return;
    }
    case X_SyncAwaitFence: {
        if (request_size < 8 || request_size % 4) throw BadLengthError();
        bool any{}; std::vector<u32> ids;
        for (size_t offset = 4; offset < request_size; offset += 4) {
            u32 id; memcpy(&id, request_buffer.data() + offset, 4);
            any |= get(id)->triggered; ids.push_back(id);
        }
        if (!any) { await_fences = std::move(ids); server.AddSyncWaiter(); }
        return;
    }
    default: throw BadRequestError();
    }
}
}


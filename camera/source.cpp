// "Nova Camera": the media source that Windows' camera service (FrameServer) loads, so that every app sees a real camera. It shows what helper.cpp puts in the shared memory.
// It runs as LocalService and the memory comes from a program of the user: every number in it is copied first and then checked.
#include "share.h"
#include <initguid.h>
#include <ks.h>
#include <ksmedia.h>
#include <ksproxy.h>
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <mfvirtualcamera.h>
#include <sddl.h>
#include <wrl.h>
#include <deque>
#include <mutex>
#include <condition_variable>
#include <thread>
#include <vector>

using namespace Microsoft::WRL;
#define TRY(x) do { HRESULT hr_ = (x); if (FAILED(hr_)) return hr_; } while (0)

struct Size { UINT32 w, h; };
static const Size SIZES[] = {{1280, 720}, {1920, 1080}, {640, 480}};

// ---------- the picture ----------

struct Shared {
    HANDLE h = nullptr;
    Share* at = nullptr;
    LONG last = 0;
    ULONGLONG changed = 0;
    void open() {
        SECURITY_ATTRIBUTES a = {sizeof a};
        if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(L"D:(A;;GA;;;SY)(A;;GA;;;LS)(A;;GRGW;;;IU)", SDDL_REVISION_1, &a.lpSecurityDescriptor, nullptr)) return;
        h = CreateFileMappingW(INVALID_HANDLE_VALUE, &a, PAGE_READWRITE, 0, SHARE_SIZE, SHARE_NAME);
        LocalFree(a.lpSecurityDescriptor);
        if (h) at = (Share*)MapViewOfFile(h, FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, SHARE_SIZE);
    }
    void close() {
        if (at) UnmapViewOfFile(at);
        if (h) CloseHandle(h);
        at = nullptr; h = nullptr; last = 0;
    }
};

// One plane, made to fit in the middle. step: bytes per point (2 for the colours).
static void fit(const BYTE* from, UINT32 fw, UINT32 fh, BYTE* to, UINT32 tw, UINT32 th, UINT32 iw, UINT32 ih, UINT32 step) {
    UINT32 left = (tw - iw) / 2, top = (th - ih) / 2;
    std::vector<UINT32> xs(iw), xf(iw);
    for (UINT32 x = 0; x < iw; x++) {
        UINT32 p = iw > 1 ? (UINT32)((UINT64)x * (fw - 1) * 256 / (iw - 1)) : 0;
        xs[x] = p >> 8; xf[x] = p & 255;
    }
    for (UINT32 y = 0; y < ih; y++) {
        UINT32 p = ih > 1 ? (UINT32)((UINT64)y * (fh - 1) * 256 / (ih - 1)) : 0, f = p & 255;
        const BYTE* a = from + (size_t)(p >> 8) * fw * step;
        const BYTE* b = (p >> 8) + 1 < fh ? a + fw * step : a;
        BYTE* o = to + ((size_t)(top + y) * tw + left) * step;
        for (UINT32 x = 0; x < iw; x++) {
            UINT32 i = xs[x] * step, j = xs[x] + 1 < fw ? i + step : i, g = xf[x];
            for (UINT32 k = 0; k < step; k++)
                *o++ = (BYTE)(((a[i + k] * (256 - g) + a[j + k] * g) * (256 - f) + (b[i + k] * (256 - g) + b[j + k] * g) * f) >> 16);
        }
    }
}

static void paint(Shared& s, BYTE* to, Size t) {
    memset(to, 16, (size_t)t.w * t.h);
    memset(to + (size_t)t.w * t.h, 128, (size_t)t.w * t.h / 2);
    if (!s.at) return;
    InterlockedIncrement(&s.at->beat);
    LONG n = s.at->n;
    ULONGLONG now = GetTickCount64();
    if (n != s.last) { s.last = n; s.changed = now; }
    if (n == 0 || now - s.changed > 3000) return;
    UINT32 i = (UINT32)n % 3, w = s.at->size[i].w, h = s.at->size[i].h;
    MemoryBarrier();
    if (w < 16 || h < 16 || w > 7680 || h > 4320 || w % 2 || h % 2 || (UINT64)w * h * 3 / 2 > SHARE_MAX) return;
    const BYTE* from = share_picture(s.at, i);
    if (w == t.w && h == t.h) { memcpy(to, from, (size_t)w * h * 3 / 2); return; }
    UINT32 iw = t.w, ih = (UINT32)((UINT64)t.w * h / w);
    if (ih > t.h) { ih = t.h; iw = (UINT32)((UINT64)t.h * w / h); }
    iw &= ~3u; ih &= ~3u;
    if (!iw || !ih) return;
    fit(from, w, h, to, t.w, t.h, iw, ih, 1);
    fit(from + (size_t)w * h, w / 2, h / 2, to + (size_t)t.w * t.h, t.w / 2, t.h / 2, iw / 2, ih / 2, 2);
}

// ---------- the stream ----------

class Stream : public RuntimeClass<RuntimeClassFlags<ClassicCom>, ChainInterfaces<IMFMediaStream2, IMFMediaStream, IMFMediaEventGenerator>, IKsControl> {
    std::mutex lock;
    std::condition_variable wake;
    std::deque<ComPtr<IUnknown>> asked;
    std::thread work;
    bool stop = false, dead = false;
    MF_STREAM_STATE state = MF_STREAM_STATE_STOPPED;
    ComPtr<IMFMediaEventQueue> events;
    ComPtr<IMFMediaSource> source;
    Size size = SIZES[0];
public:
    ComPtr<IMFStreamDescriptor> about;
    ComPtr<IMFAttributes> facts;

    HRESULT make(IMFMediaSource* from) {
        source = from;
        TRY(MFCreateEventQueue(&events));
        TRY(MFCreateAttributes(&facts, 4));
        ComPtr<IMFMediaType> kinds[ARRAYSIZE(SIZES)];
        IMFMediaType* list[ARRAYSIZE(SIZES)];
        for (UINT32 i = 0; i < ARRAYSIZE(SIZES); i++) {
            Size s = SIZES[i];
            TRY(MFCreateMediaType(&kinds[i]));
            IMFMediaType* k = list[i] = kinds[i].Get();
            TRY(k->SetGUID(MF_MT_MAJOR_TYPE, MFMediaType_Video));
            TRY(k->SetGUID(MF_MT_SUBTYPE, MFVideoFormat_NV12));
            TRY(MFSetAttributeSize(k, MF_MT_FRAME_SIZE, s.w, s.h));
            TRY(MFSetAttributeRatio(k, MF_MT_FRAME_RATE, 30, 1));
            TRY(MFSetAttributeRatio(k, MF_MT_PIXEL_ASPECT_RATIO, 1, 1));
            TRY(k->SetUINT32(MF_MT_DEFAULT_STRIDE, s.w));
            TRY(k->SetUINT32(MF_MT_SAMPLE_SIZE, s.w * s.h * 3 / 2));
            TRY(k->SetUINT32(MF_MT_FIXED_SIZE_SAMPLES, 1));
            TRY(k->SetUINT32(MF_MT_ALL_SAMPLES_INDEPENDENT, 1));
            TRY(k->SetUINT32(MF_MT_INTERLACE_MODE, MFVideoInterlace_Progressive));
            TRY(k->SetUINT32(MF_MT_AVG_BITRATE, s.w * s.h * 12 * 30));
            TRY(k->SetUINT32(MF_MT_VIDEO_NOMINAL_RANGE, MFNominalRange_16_235));
            TRY(k->SetUINT32(MF_MT_YUV_MATRIX, MFVideoTransferMatrix_BT709));
        }
        TRY(MFCreateStreamDescriptor(0, ARRAYSIZE(SIZES), list, &about));
        ComPtr<IMFMediaTypeHandler> h;
        TRY(about->GetMediaTypeHandler(&h));
        TRY(h->SetCurrentMediaType(list[0]));
        for (IMFAttributes* a : {(IMFAttributes*)about.Get(), facts.Get()}) {
            TRY(a->SetGUID(MF_DEVICESTREAM_STREAM_CATEGORY, PINNAME_VIDEO_CAPTURE));
            TRY(a->SetUINT32(MF_DEVICESTREAM_STREAM_ID, 0));
            TRY(a->SetUINT32(MF_DEVICESTREAM_FRAMESERVER_SHARED, 1));
            TRY(a->SetUINT32(MF_DEVICESTREAM_ATTRIBUTE_FRAMESOURCE_TYPES, MFFrameSourceTypes_Color));
        }
        return S_OK;
    }
    HRESULT begin(IMFMediaType* kind) {
        end(false);
        if (kind) {
            UINT32 w = 0, h = 0;
            TRY(MFGetAttributeSize(kind, MF_MT_FRAME_SIZE, &w, &h));
            bool known = false;
            for (Size s : SIZES) known = known || s.w == w && s.h == h;
            if (!known) return MF_E_INVALIDMEDIATYPE;
            size = {w, h};
        }
        std::lock_guard<std::mutex> l(lock);
        if (dead) return MF_E_SHUTDOWN;
        stop = false;
        state = MF_STREAM_STATE_RUNNING;
        try { work = std::thread([this] { run(); }); } catch (...) { return E_OUTOFMEMORY; }
        return events->QueueEventParamVar(MEStreamStarted, GUID_NULL, S_OK, nullptr);
    }
    HRESULT end(bool tell) {
        { std::lock_guard<std::mutex> l(lock); stop = true; asked.clear(); state = MF_STREAM_STATE_STOPPED; }
        wake.notify_all();
        if (work.joinable()) work.join();
        return tell ? events->QueueEventParamVar(MEStreamStopped, GUID_NULL, S_OK, nullptr) : S_OK;
    }
    void shutdown() {
        end(false);
        { std::lock_guard<std::mutex> l(lock); if (dead) return; dead = true; }
        events->Shutdown();
        source.Reset();
    }
    // At most 30 pictures in a second, however fast they are asked for.
    void run() {
        Shared s;
        s.open();
        LONGLONG next = MFGetSystemTime();
        for (;;) {
            ComPtr<IUnknown> token;
            {
                std::unique_lock<std::mutex> l(lock);
                wake.wait(l, [this] { return stop || !asked.empty(); });
                LONGLONG wait = next - MFGetSystemTime();
                if (!stop && wait > 0) wake.wait_for(l, std::chrono::microseconds(wait / 10), [this] { return stop; });
                if (stop) break;
                if (asked.empty()) continue;
                token = asked.front();
                asked.pop_front();
            }
            LONGLONG now = MFGetSystemTime();
            next = max(next + 333333, now - 333333);
            HRESULT hr = send(s, token.Get(), now);
            if (FAILED(hr)) events->QueueEventParamVar(MEError, GUID_NULL, hr, nullptr);
        }
        s.close();
    }
    HRESULT send(Shared& s, IUnknown* token, LONGLONG now) {
        ComPtr<IMFSample> sample;
        ComPtr<IMFMediaBuffer> b;
        DWORD n = size.w * size.h * 3 / 2;
        TRY(MFCreateMemoryBuffer(n, &b));
        BYTE* p;
        TRY(b->Lock(&p, nullptr, nullptr));
        paint(s, p, size);
        TRY(b->Unlock());
        TRY(b->SetCurrentLength(n));
        TRY(MFCreateSample(&sample));
        TRY(sample->AddBuffer(b.Get()));
        TRY(sample->SetSampleTime(now));
        TRY(sample->SetSampleDuration(333333));
        if (token) TRY(sample->SetUnknown(MFSampleExtension_Token, token));
        return events->QueueEventParamUnk(MEMediaSample, GUID_NULL, S_OK, sample.Get());
    }

    STDMETHODIMP GetEvent(DWORD f, IMFMediaEvent** e) override { ComPtr<IMFMediaEventQueue> q = events; return q->GetEvent(f, e); }
    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* c, IUnknown* s) override { return events->BeginGetEvent(c, s); }
    STDMETHODIMP EndGetEvent(IMFAsyncResult* r, IMFMediaEvent** e) override { return events->EndGetEvent(r, e); }
    STDMETHODIMP QueueEvent(MediaEventType t, REFGUID g, HRESULT hr, const PROPVARIANT* v) override { return events->QueueEventParamVar(t, g, hr, v); }
    STDMETHODIMP GetMediaSource(IMFMediaSource** s) override {
        if (!s) return E_POINTER;
        std::lock_guard<std::mutex> l(lock);
        return dead ? MF_E_SHUTDOWN : source.CopyTo(s);
    }
    STDMETHODIMP GetStreamDescriptor(IMFStreamDescriptor** d) override { return d ? about.CopyTo(d) : E_POINTER; }
    STDMETHODIMP RequestSample(IUnknown* token) override {
        {
            std::lock_guard<std::mutex> l(lock);
            if (dead) return MF_E_SHUTDOWN;
            if (state != MF_STREAM_STATE_RUNNING) return MF_E_INVALIDREQUEST;
            if (asked.size() >= 64) return MF_E_NOTACCEPTING;
            asked.push_back(token);
        }
        wake.notify_all();
        return S_OK;
    }
    STDMETHODIMP SetStreamState(MF_STREAM_STATE s) override {
        if (s == state) return S_OK;
        if (s == MF_STREAM_STATE_RUNNING) return begin(nullptr);
        if (s == MF_STREAM_STATE_STOPPED) return end(true);
        return MF_E_INVALID_STATE_TRANSITION;
    }
    STDMETHODIMP GetStreamState(MF_STREAM_STATE* s) override { if (!s) return E_POINTER; *s = state; return S_OK; }
    STDMETHODIMP KsProperty(PKSPROPERTY, ULONG, LPVOID, ULONG, ULONG*) override { return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND); }
    STDMETHODIMP KsMethod(PKSMETHOD, ULONG, LPVOID, ULONG, ULONG*) override { return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND); }
    STDMETHODIMP KsEvent(PKSEVENT, ULONG, LPVOID, ULONG, ULONG*) override { return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND); }
};

// ---------- the source ----------

class Source : public RuntimeClass<RuntimeClassFlags<ClassicCom>, ChainInterfaces<IMFMediaSourceEx, IMFMediaSource, IMFMediaEventGenerator>, IMFGetService, IKsControl, IMFSampleAllocatorControl> {
    std::mutex lock;
    bool dead = false, told = false;
    ComPtr<IMFMediaEventQueue> events;
    ComPtr<IMFPresentationDescriptor> about;
    ComPtr<IMFAttributes> facts;
    ComPtr<Stream> stream;
public:
    HRESULT make(IMFAttributes* given) {
        TRY(MFCreateEventQueue(&events));
        TRY(MFCreateAttributes(&facts, 8));
        if (given) TRY(given->CopyAllItems(facts.Get()));
        ComPtr<IMFSensorProfileCollection> all;
        ComPtr<IMFSensorProfile> one;
        TRY(MFCreateSensorProfileCollection(&all));
        TRY(MFCreateSensorProfile(KSCAMERAPROFILE_Legacy, 0, nullptr, &one));
        TRY(one->AddProfileFilter(0, L"((RES==;FRT<=30,1;SUT==))"));
        TRY(all->AddProfile(one.Get()));
        TRY(facts->SetUnknown(MF_DEVICEMFT_SENSORPROFILE_COLLECTION, all.Get()));
        stream = Make<Stream>();
        if (!stream) return E_OUTOFMEMORY;
        TRY(stream->make(this));
        IMFStreamDescriptor* d = stream->about.Get();
        TRY(MFCreatePresentationDescriptor(1, &d, &about));
        return about->SelectStream(0);
    }
    STDMETHODIMP GetEvent(DWORD f, IMFMediaEvent** e) override { ComPtr<IMFMediaEventQueue> q = events; return q->GetEvent(f, e); }
    STDMETHODIMP BeginGetEvent(IMFAsyncCallback* c, IUnknown* s) override { return events->BeginGetEvent(c, s); }
    STDMETHODIMP EndGetEvent(IMFAsyncResult* r, IMFMediaEvent** e) override { return events->EndGetEvent(r, e); }
    STDMETHODIMP QueueEvent(MediaEventType t, REFGUID g, HRESULT hr, const PROPVARIANT* v) override { return events->QueueEventParamVar(t, g, hr, v); }
    STDMETHODIMP GetCharacteristics(DWORD* c) override { if (!c) return E_POINTER; *c = MFMEDIASOURCE_IS_LIVE; return dead ? MF_E_SHUTDOWN : S_OK; }
    STDMETHODIMP CreatePresentationDescriptor(IMFPresentationDescriptor** d) override {
        if (!d) return E_POINTER;
        std::lock_guard<std::mutex> l(lock);
        return dead ? MF_E_SHUTDOWN : about->Clone(d);
    }
    STDMETHODIMP Start(IMFPresentationDescriptor* d, const GUID* format, const PROPVARIANT* from) override {
        if (!d || !from) return E_INVALIDARG;
        if (format && *format != GUID_NULL) return MF_E_UNSUPPORTED_TIME_FORMAT;
        std::lock_guard<std::mutex> l(lock);
        if (dead) return MF_E_SHUTDOWN;
        BOOL on = FALSE;
        ComPtr<IMFStreamDescriptor> sd;
        TRY(d->GetStreamDescriptorByIndex(0, &on, &sd));
        if (on) {
            ComPtr<IMFMediaTypeHandler> h;
            ComPtr<IMFMediaType> kind;
            TRY(sd->GetMediaTypeHandler(&h));
            TRY(h->GetCurrentMediaType(&kind));
            TRY(events->QueueEventParamUnk(told ? MEUpdatedStream : MENewStream, GUID_NULL, S_OK, (IMFMediaStream2*)stream.Get()));
            told = true;
            TRY(stream->begin(kind.Get()));
        } else stream->end(false);
        PROPVARIANT now;
        PropVariantInit(&now);
        now.vt = VT_I8;
        now.hVal.QuadPart = MFGetSystemTime();
        return events->QueueEventParamVar(MESourceStarted, GUID_NULL, S_OK, &now);
    }
    STDMETHODIMP Stop() override {
        std::lock_guard<std::mutex> l(lock);
        if (dead) return MF_E_SHUTDOWN;
        TRY(stream->end(true));
        return events->QueueEventParamVar(MESourceStopped, GUID_NULL, S_OK, nullptr);
    }
    STDMETHODIMP Pause() override { return MF_E_INVALID_STATE_TRANSITION; }
    STDMETHODIMP Shutdown() override {
        std::lock_guard<std::mutex> l(lock);
        if (dead) return MF_E_SHUTDOWN;
        dead = true;
        stream->shutdown();
        return events->Shutdown();
    }
    STDMETHODIMP GetSourceAttributes(IMFAttributes** a) override { return a ? facts.CopyTo(a) : E_POINTER; }
    STDMETHODIMP GetStreamAttributes(DWORD id, IMFAttributes** a) override { return !a ? E_POINTER : id ? MF_E_INVALIDSTREAMNUMBER : stream->facts.CopyTo(a); }
    STDMETHODIMP SetD3DManager(IUnknown*) override { return S_OK; }
    STDMETHODIMP GetService(REFGUID, REFIID, LPVOID* o) override { if (o) *o = nullptr; return MF_E_UNSUPPORTED_SERVICE; }
    STDMETHODIMP SetDefaultAllocator(DWORD, IUnknown*) override { return S_OK; }
    STDMETHODIMP GetAllocatorUsage(DWORD id, DWORD* in, MFSampleAllocatorUsage* use) override {
        if (!in || !use) return E_POINTER;
        if (id) return MF_E_INVALIDSTREAMNUMBER;
        *in = 0;
        *use = MFSampleAllocatorUsage_UsesCustomAllocator;
        return S_OK;
    }
    STDMETHODIMP KsProperty(PKSPROPERTY, ULONG, LPVOID, ULONG, ULONG*) override { return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND); }
    STDMETHODIMP KsMethod(PKSMETHOD, ULONG, LPVOID, ULONG, ULONG*) override { return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND); }
    STDMETHODIMP KsEvent(PKSEVENT, ULONG, LPVOID, ULONG, ULONG*) override { return HRESULT_FROM_WIN32(ERROR_SET_NOT_FOUND); }
};

// ---------- what Windows creates first ----------

#define PASS(name, args, call) STDMETHODIMP name args override { return facts->name call; }
class Activate : public RuntimeClass<RuntimeClassFlags<ClassicCom>, ChainInterfaces<IMFActivate, IMFAttributes>> {
    ComPtr<IMFAttributes> facts;
    ComPtr<Source> source;
public:
    HRESULT RuntimeClassInitialize() { return MFCreateAttributes(&facts, 8); }
    STDMETHODIMP ActivateObject(REFIID id, void** o) override {
        if (!o) return E_POINTER;
        *o = nullptr;
        if (!source) {
            ComPtr<Source> s = Make<Source>();
            if (!s) return E_OUTOFMEMORY;
            TRY(s->make(facts.Get()));
            source = s;
        }
        return source.CopyTo(id, o);
    }
    STDMETHODIMP ShutdownObject() override { return S_OK; }
    STDMETHODIMP DetachObject() override { source.Reset(); return S_OK; }
    PASS(GetItem, (REFGUID k, PROPVARIANT* v), (k, v))
    PASS(GetItemType, (REFGUID k, MF_ATTRIBUTE_TYPE* t), (k, t))
    PASS(CompareItem, (REFGUID k, REFPROPVARIANT v, BOOL* r), (k, v, r))
    PASS(Compare, (IMFAttributes* a, MF_ATTRIBUTES_MATCH_TYPE t, BOOL* r), (a, t, r))
    PASS(GetUINT32, (REFGUID k, UINT32* v), (k, v))
    PASS(GetUINT64, (REFGUID k, UINT64* v), (k, v))
    PASS(GetDouble, (REFGUID k, double* v), (k, v))
    PASS(GetGUID, (REFGUID k, GUID* v), (k, v))
    PASS(GetStringLength, (REFGUID k, UINT32* n), (k, n))
    PASS(GetString, (REFGUID k, LPWSTR v, UINT32 n, UINT32* m), (k, v, n, m))
    PASS(GetAllocatedString, (REFGUID k, LPWSTR* v, UINT32* n), (k, v, n))
    PASS(GetBlobSize, (REFGUID k, UINT32* n), (k, n))
    PASS(GetBlob, (REFGUID k, UINT8* v, UINT32 n, UINT32* m), (k, v, n, m))
    PASS(GetAllocatedBlob, (REFGUID k, UINT8** v, UINT32* n), (k, v, n))
    PASS(GetUnknown, (REFGUID k, REFIID id, LPVOID* o), (k, id, o))
    PASS(SetItem, (REFGUID k, REFPROPVARIANT v), (k, v))
    PASS(DeleteItem, (REFGUID k), (k))
    PASS(DeleteAllItems, (), ())
    PASS(SetUINT32, (REFGUID k, UINT32 v), (k, v))
    PASS(SetUINT64, (REFGUID k, UINT64 v), (k, v))
    PASS(SetDouble, (REFGUID k, double v), (k, v))
    PASS(SetGUID, (REFGUID k, REFGUID v), (k, v))
    PASS(SetString, (REFGUID k, LPCWSTR v), (k, v))
    PASS(SetBlob, (REFGUID k, const UINT8* v, UINT32 n), (k, v, n))
    PASS(SetUnknown, (REFGUID k, IUnknown* v), (k, v))
    PASS(LockStore, (), ())
    PASS(UnlockStore, (), ())
    PASS(GetCount, (UINT32* n), (n))
    PASS(GetItemByIndex, (UINT32 i, GUID* k, PROPVARIANT* v), (i, k, v))
    PASS(CopyAllItems, (IMFAttributes* a), (a))
};

class Factory : public RuntimeClass<RuntimeClassFlags<ClassicCom>, IClassFactory> {
public:
    STDMETHODIMP CreateInstance(IUnknown* outer, REFIID id, void** o) override {
        if (!o) return E_POINTER;
        *o = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        ComPtr<Activate> a;
        TRY(MakeAndInitialize<Activate>(&a));
        return a.CopyTo(id, o);
    }
    STDMETHODIMP LockServer(BOOL) override { return S_OK; }
};

STDAPI DllGetClassObject(REFCLSID id, REFIID want, void** o) {
    CLSID mine;
    if (!o) return E_POINTER;
    *o = nullptr;
    if (FAILED(CLSIDFromString(CAMERA_ID, &mine)) || id != mine) return CLASS_E_CLASSNOTAVAILABLE;
    ComPtr<Factory> f = Make<Factory>();
    return f ? f.CopyTo(want, o) : E_OUTOFMEMORY;
}
STDAPI DllCanUnloadNow() { return S_FALSE; }        // a thread could still be on its way out

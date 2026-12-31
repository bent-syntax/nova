// novacam.exe: makes "Nova Camera" exist as long as it runs, and hands it the picture of OBS's virtual camera (or Nova's own, when OBS is closed) while an app looks.
// novacam.exe test: reads pictures from the camera like an app does, and only says numbers. With the dll as second word: from that file, without Windows' service.
#include "share.h"
#include <mfapi.h>
#include <mfidl.h>
#include <mferror.h>
#include <mfreadwrite.h>
#include <mfvirtualcamera.h>
#include <wrl/client.h>
#include <stdio.h>
#include <time.h>

using Microsoft::WRL::ComPtr;

static void say(const char* what, long n = 0) {
    char t[16];
    time_t now = time(nullptr);
    tm at;
    localtime_s(&at, &now);
    strftime(t, sizeof t, "%H:%M:%S", &at);
    printf("%s nova camera: %s", t, what);
    if (n) printf(" %08lX", n);
    printf("\n");
    fflush(stdout);
}

// The memory of OBS's camera: counters, state (2: runs), where the 3 pictures are, and their size.
struct Queue {
    HANDLE h = nullptr;
    BYTE* at = nullptr;
    SIZE_T size = 0;
    UINT32 get(UINT32 where) { return *(volatile UINT32*)(at + where); }
    bool open() {
        h = OpenFileMappingW(FILE_MAP_READ, FALSE, L"OBSVirtualCamVideo");
        if (!h) return false;
        at = (BYTE*)MapViewOfFile(h, FILE_MAP_READ, 0, 0, 0);
        MEMORY_BASIC_INFORMATION m;
        if (!at || !VirtualQuery(at, &m, sizeof m) || m.RegionSize < 80) { close(); return false; }
        size = m.RegionSize;
        return true;
    }
    void close() {
        if (at) UnmapViewOfFile(at);
        if (h) CloseHandle(h);
        at = nullptr; h = nullptr;
    }
};

static void copy(Queue& q, Share* s) {
    UINT32 w = q.get(28), h = q.get(32), from = q.get(12 + 4 * (q.get(4) % 3));
    UINT64 n = (UINT64)w * h * 3 / 2;
    if (!w || !h || n > SHARE_MAX || (UINT64)from + 32 + n > q.size) return;
    LONG next = s->n == MAXLONG ? 1 : s->n + 1;
    UINT32 i = (UINT32)next % 3;
    memcpy(share_picture(s, i), q.at + from + 32, (size_t)n);
    s->size[i].w = w;
    s->size[i].h = h;
    InterlockedExchange(&s->n, next);
}

// An app looks: until nothing was taken for a second.
static void serve(Share* s) {
    Queue q;
    LONG beat = s->beat;
    ULONGLONG seen = GetTickCount64(), tried = 0, news = 0;
    UINT32 last = 0;
    say("on");
    while (GetTickCount64() - seen < 1000) {
        ULONGLONG now = GetTickCount64();
        if (s->beat != beat) { beat = s->beat; seen = now; }
        if (!q.at && now - tried > 200) {
            tried = now;
            if (q.open()) { last = q.get(4) - 1; news = now; }
        }
        if (q.at) {
            // let go when it stands still, or OBS cannot make a new one
            if (q.get(8) == 3 || now - news > 1000 && q.get(8) != 1) { q.close(); tried = now; }
            else if (q.get(8) == 2 && q.get(4) != last) { last = q.get(4); news = now; copy(q, s); }
        }
        Sleep(8);
    }
    q.close();
    say("off");
}

static HRESULT from_file(const WCHAR* dll, IMFMediaSource** s) {
    HMODULE m = LoadLibraryW(dll);
    auto get = m ? (HRESULT(STDAPICALLTYPE*)(REFCLSID, REFIID, void**))GetProcAddress(m, "DllGetClassObject") : nullptr;
    if (!get) return HRESULT_FROM_WIN32(GetLastError());
    CLSID id;
    CLSIDFromString(CAMERA_ID, &id);
    ComPtr<IClassFactory> f;
    ComPtr<IMFActivate> a;
    HRESULT hr = get(id, IID_PPV_ARGS(&f));
    if (SUCCEEDED(hr)) hr = f->CreateInstance(nullptr, IID_PPV_ARGS(&a));
    return SUCCEEDED(hr) ? a->ActivateObject(IID_PPV_ARGS(s)) : hr;
}
static HRESULT from_windows(IMFMediaSource** s) {
    ComPtr<IMFAttributes> a;
    IMFActivate** all = nullptr;
    UINT32 n = 0;
    MFCreateAttributes(&a, 1);
    a->SetGUID(MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE, MF_DEVSOURCE_ATTRIBUTE_SOURCE_TYPE_VIDCAP_GUID);
    HRESULT hr = MFEnumDeviceSources(a.Get(), &all, &n);
    if (FAILED(hr)) return hr;
    IMFActivate* mine = nullptr;
    for (UINT32 i = 0; i < n; i++) {
        WCHAR* name = nullptr;
        UINT32 len;
        all[i]->GetAllocatedString(MF_DEVSOURCE_ATTRIBUTE_FRIENDLY_NAME, &name, &len);
        printf("camera: %ls\n", name ? name : L"?");
        if (name && wcsstr(name, CAMERA_NAME)) mine = all[i];
        CoTaskMemFree(name);
    }
    return mine ? mine->ActivateObject(IID_PPV_ARGS(s)) : MF_E_NOT_FOUND;
}

static int test(const WCHAR* dll) {
    ComPtr<IMFMediaSource> s;
    ComPtr<IMFSourceReader> r;
    HRESULT hr = dll ? from_file(dll, &s) : from_windows(&s);
    if (FAILED(hr)) { say("does not open", hr); return 1; }
    hr = MFCreateSourceReaderFromMediaSource(s.Get(), nullptr, &r);
    if (FAILED(hr)) { say("no reader", hr); return 1; }
    ComPtr<IMFMediaType> k;
    for (DWORD i = 0; SUCCEEDED(r->GetNativeMediaType(MF_SOURCE_READER_FIRST_VIDEO_STREAM, i, &k)); i++) {
        UINT32 w = 0, h = 0;
        GUID sub = {};
        MFGetAttributeSize(k.Get(), MF_MT_FRAME_SIZE, &w, &h);
        k->GetGUID(MF_MT_SUBTYPE, &sub);
        printf("size: %ux%u %.4s\n", w, h, (char*)&sub.Data1);
    }
    ULONGLONG t = GetTickCount64();
    int got = 0;
    UINT32 changed = 0, before = 0;
    while (GetTickCount64() - t < 4000) {
        DWORD flags = 0;
        ComPtr<IMFSample> x;
        hr = r->ReadSample(MF_SOURCE_READER_FIRST_VIDEO_STREAM, 0, nullptr, &flags, nullptr, &x);
        if (FAILED(hr) || flags & MF_SOURCE_READERF_ERROR) { say("no picture", hr); return 1; }
        if (!x) continue;
        ComPtr<IMFMediaBuffer> b;
        BYTE* p;
        DWORD len;
        if (FAILED(x->ConvertToContiguousBuffer(&b)) || FAILED(b->Lock(&p, nullptr, &len))) continue;
        UINT64 sum = 0;
        for (DWORD i = 0; i < len * 2 / 3; i += 7) sum += p[i];
        b->Unlock();
        if (got && (UINT32)sum != before) changed++;
        before = (UINT32)sum;
        got++;
        if (got % 30 == 0) printf("light: %llu\n", sum / (len * 2 / 3 / 7 + 1));
    }
    printf("pictures: %d in 4 s, %u of them new\n", got, changed);
    s->Shutdown();
    return got > 60 ? 0 : 1;
}

int wmain(int n, WCHAR** arg) {
    HRESULT hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    if (SUCCEEDED(hr)) hr = MFStartup(MF_VERSION);
    if (FAILED(hr)) { say("no Media Foundation", hr); return 1; }
    if (n > 1 && !wcscmp(arg[1], L"test")) return test(n > 2 ? arg[2] : nullptr);
    ComPtr<IMFVirtualCamera> cam;
    hr = MFCreateVirtualCamera(MFVirtualCameraType_SoftwareCameraSource, MFVirtualCameraLifetime_Session, MFVirtualCameraAccess_CurrentUser, CAMERA_NAME, CAMERA_ID, nullptr, 0, &cam);
    if (SUCCEEDED(hr)) hr = cam->Start(nullptr);
    if (FAILED(hr)) { say("Windows does not make it (is install.ps1 done?)", hr); return 1; }
    say("ready");
    for (;;) {
        HANDLE h = OpenFileMappingW(FILE_MAP_READ | FILE_MAP_WRITE, FALSE, SHARE_NAME);
        if (h) {
            Share* s = (Share*)MapViewOfFile(h, FILE_MAP_READ | FILE_MAP_WRITE, 0, 0, SHARE_SIZE);
            if (s) { serve(s); UnmapViewOfFile(s); }
            CloseHandle(h);
        }
        Sleep(200);
    }
}

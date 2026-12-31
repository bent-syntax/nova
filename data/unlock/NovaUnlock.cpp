// Windows sign-in add-on (credential provider) that unlocks the owner's own locked session when Nova says so.
// Until then it does nothing, except showing the status box that Nova draws (Bubble.h). No voice, network or Bluetooth code in here: this runs inside the sign-in screen as SYSTEM.
// - Listens on \\.\pipe\NovaUnlock-<session>: only programs of the owner on this PC, in the same session, can open it.
// - Only answers when that session really is locked and belongs to the owner: never a first sign-in, never an administrator prompt.
// - One message is good for one attempt within 10 seconds. A refused password switches it off until install.ps1 is run again.
// The password is a private LSA secret (install.ps1 stores it). See README.md, "Unlocking by voice".
#include <windows.h>
#include <credentialprovider.h>
#include <ntsecapi.h>
#include <wincred.h>
#include <sddl.h>
#include <wtsapi32.h>
#include <new>
#include <atomic>
#include <string>
#include <vector>
#include <wchar.h>
#include "Bubble.h"

// {5B8C0C3E-6E0B-4E0D-9B57-3C1E5A7D42F1}
static const CLSID CLSID_Nova = {0x5b8c0c3e, 0x6e0b, 0x4e0d, {0x9b, 0x57, 0x3c, 0x1e, 0x5a, 0x7d, 0x42, 0xf1}};
static const wchar_t KEY[] = L"SOFTWARE\\NovaUnlock";
static wchar_t SECRET[] = L"L$NovaUnlock";
static std::atomic<long> g_refs{0};

struct Handle { HANDLE h = nullptr; Handle(HANDLE x = nullptr) : h(x) {} ~Handle() { if (h && h != INVALID_HANDLE_VALUE) CloseHandle(h); } Handle(const Handle&) = delete; Handle& operator=(const Handle&) = delete; };

[[maybe_unused]] static std::wstring setting(const wchar_t* name) {
    wchar_t b[256] = {}; DWORD n = sizeof b;
    return RegGetValueW(HKEY_LOCAL_MACHINE, KEY, name, RRF_RT_REG_SZ, nullptr, b, &n) == ERROR_SUCCESS ? b : L"";
}
static std::wstring owner_sid() {
#ifdef NOVA_TEST
    BYTE b[256]; DWORD n = sizeof b; LPWSTR s = nullptr; std::wstring r;   // nothing is installed: whoever runs the test
    if (GetTokenInformation(GetCurrentProcessToken(), TokenUser, b, n, &n) && ConvertSidToStringSidW(((TOKEN_USER*)b)->User.Sid, &s)) { r = s; LocalFree(s); }
    return r;
#else
    return setting(L"Owner");
#endif
}
static bool switched_off() {
    DWORD v = 0, n = sizeof v; return RegGetValueW(HKEY_LOCAL_MACHINE, KEY, L"Off", RRF_RT_REG_DWORD, nullptr, &v, &n) == ERROR_SUCCESS && v;
}
static bool crashes() {   // three starts in a row that did not survive 5 seconds: stay out, so a fault in here cannot block the sign-in screen
    DWORD v = 0, n = sizeof v; return RegGetValueW(HKEY_LOCAL_MACHINE, KEY, L"Starts", RRF_RT_REG_DWORD, nullptr, &v, &n) == ERROR_SUCCESS && v >= 3;
}
static void starts(bool one_more) {
#ifndef NOVA_TEST
    HKEY k; if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, KEY, 0, KEY_READ | KEY_WRITE, &k)) return;   // not installed
    DWORD v = 0, n = sizeof v; RegGetValueW(k, nullptr, L"Starts", RRF_RT_REG_DWORD, nullptr, &v, &n); v = one_more ? v + 1 : 0;
    RegSetValueExW(k, L"Starts", 0, REG_DWORD, (BYTE*)&v, sizeof v); RegFlushKey(k); RegCloseKey(k);
#else
    (void)one_more;
#endif
}
static void note(const wchar_t* what) {   // the last thing that happened, for finding faults; never contains anything secret
    SYSTEMTIME t; GetLocalTime(&t); wchar_t b[200];
    swprintf_s(b, L"%04u-%02u-%02u %02u:%02u:%02u %s", t.wYear, t.wMonth, t.wDay, t.wHour, t.wMinute, t.wSecond, what);
#ifndef NOVA_TEST
    RegSetKeyValueW(HKEY_LOCAL_MACHINE, KEY, L"Last", REG_SZ, b, (DWORD)((wcslen(b) + 1) * sizeof(wchar_t)));
#endif
}
static DWORD my_session() { DWORD s = 0xFFFFFFFF; ProcessIdToSessionId(GetCurrentProcessId(), &s); return s; }

static bool owner_name(std::wstring& domain, std::wstring& user) {
#ifdef NOVA_TEST
    domain = L"."; user = L"nova-test-no-such-user"; return true;
#else
    PSID sid = nullptr; if (!ConvertStringSidToSidW(owner_sid().c_str(), &sid)) return false;
    wchar_t u[257], d[257]; DWORD nu = 257, nd = 257; SID_NAME_USE use;
    bool ok = LookupAccountSidW(nullptr, sid, u, &nu, d, &nd, &use) && use == SidTypeUser; LocalFree(sid);
    if (ok) { domain = d; user = u; } return ok;
#endif
}

static bool session_locked_by_owner() {
#ifdef NOVA_TEST
    return true;
#else
    std::wstring d, u; if (!owner_name(d, u)) return false;
    WTSINFOEXW* i = nullptr; DWORD n = 0;
    if (!WTSQuerySessionInformationW(WTS_CURRENT_SERVER_HANDLE, my_session(), WTSSessionInfoEx, (LPWSTR*)&i, &n)) return false;
    bool ok = n >= sizeof(WTSINFOEXW) && i->Level == 1 && i->Data.WTSInfoExLevel1.SessionFlags == WTS_SESSIONSTATE_LOCK
        && !_wcsicmp(i->Data.WTSInfoExLevel1.UserName, u.c_str()) && !_wcsicmp(i->Data.WTSInfoExLevel1.DomainName, d.c_str());
    WTSFreeMemory(i); return ok;
#endif
}

struct Password {   // wiped as soon as it is out of scope
    std::vector<wchar_t> v;
    ~Password() { if (!v.empty()) SecureZeroMemory(v.data(), v.size() * sizeof(wchar_t)); }
    bool read() {
#ifdef NOVA_TEST
        const wchar_t t[] = L"not a real password"; v.assign(t, t + ARRAYSIZE(t)); return true;
#else
        LSA_OBJECT_ATTRIBUTES a = {}; LSA_HANDLE p = nullptr;
        if (LsaOpenPolicy(nullptr, &a, POLICY_GET_PRIVATE_INFORMATION, &p)) return false;
        LSA_UNICODE_STRING k = {(USHORT)(sizeof SECRET - sizeof(wchar_t)), (USHORT)sizeof SECRET, SECRET}, *s = nullptr;
        NTSTATUS r = LsaRetrievePrivateData(p, &k, &s); LsaClose(p);
        bool ok = !r && s && s->Buffer && s->Length >= sizeof(wchar_t) && s->Length <= 512;
        if (ok) { v.reserve(s->Length / sizeof(wchar_t) + 1); v.assign(s->Buffer, s->Buffer + s->Length / sizeof(wchar_t)); v.push_back(0); }
        if (s) { if (s->Buffer) SecureZeroMemory(s->Buffer, s->Length); LsaFreeMemory(s); }
        return ok;
#endif
    }
    bool protect() {   // encrypted for this sign-in session, as Microsoft's own sample does
        CRED_PROTECTION_TYPE t; if (CredIsProtectedW(v.data(), &t) && t != CredUnprotected) return true;
        DWORD n = 0; CredProtectW(FALSE, v.data(), (DWORD)v.size(), nullptr, &n, nullptr); if (GetLastError() != ERROR_INSUFFICIENT_BUFFER || !n) return false;
        std::vector<wchar_t> o(n); if (!CredProtectW(FALSE, v.data(), (DWORD)v.size(), o.data(), &n, nullptr)) return false;
        SecureZeroMemory(v.data(), v.size() * sizeof(wchar_t)); v.swap(o); return true;
    }
};

// KERB_INTERACTIVE_UNLOCK_LOGON in one block, with offsets instead of pointers: the form that LogonUI wants.
static HRESULT pack(const std::wstring& d, const std::wstring& u, const Password& p, CREDENTIAL_PROVIDER_USAGE_SCENARIO cpus, BYTE** out, DWORD* size) {
    size_t nd = d.size() * 2, nu = u.size() * 2, np = wcslen(p.v.data()) * 2, total = sizeof(KERB_INTERACTIVE_UNLOCK_LOGON) + nd + nu + np;
    if (nd > 1024 || nu > 1024 || np > 4096) return E_INVALIDARG;
    BYTE* b = (BYTE*)CoTaskMemAlloc(total); if (!b) return E_OUTOFMEMORY;
    ZeroMemory(b, total); auto* k = (KERB_INTERACTIVE_UNLOCK_LOGON*)b; size_t at = sizeof *k;
    k->Logon.MessageType = cpus == CPUS_UNLOCK_WORKSTATION ? KerbWorkstationUnlockLogon : KerbInteractiveLogon;
    auto put = [&](UNICODE_STRING& s, const wchar_t* x, size_t n) { s.Length = s.MaximumLength = (USHORT)n; s.Buffer = (PWSTR)at; memcpy(b + at, x, n); at += n; };
    put(k->Logon.LogonDomainName, d.c_str(), nd); put(k->Logon.UserName, u.c_str(), nu); put(k->Logon.Password, p.v.data(), np);
    *out = b; *size = (DWORD)total; return S_OK;
}
static HRESULT negotiate(ULONG* id) {
    HANDLE l = nullptr; if (LsaConnectUntrusted(&l)) return E_FAIL;
    char n[] = "Negotiate"; LSA_STRING s = {(USHORT)(sizeof n - 1), (USHORT)sizeof n, n};
    NTSTATUS r = LsaLookupAuthenticationPackage(l, &s, id); LsaDeregisterLogonProcess(l); return r ? E_FAIL : S_OK;
}

struct Approval {   // one approval, one use, ten seconds
    std::atomic<ULONGLONG> until{0};
    void give() { until = GetTickCount64() + 10000; }
    bool there() const { return GetTickCount64() < until; }
    bool take() { return GetTickCount64() < until.exchange(0); }
};

class Credential : public ICredentialProviderCredential2 {
    std::atomic<long> refs{1}; Approval& ok; CREDENTIAL_PROVIDER_USAGE_SCENARIO cpus; IUnknown* owner;   // owner keeps the Approval alive
public:
    Credential(Approval& a, CREDENTIAL_PROVIDER_USAGE_SCENARIO c, IUnknown* o) : ok(a), cpus(c), owner(o) { owner->AddRef(); g_refs++; }
    ~Credential() { owner->Release(); g_refs--; }
    IFACEMETHODIMP QueryInterface(REFIID i, void** p) override {
        if (!p) return E_POINTER; *p = nullptr;
        if (i != IID_IUnknown && i != IID_ICredentialProviderCredential && i != IID_ICredentialProviderCredential2) return E_NOINTERFACE;
        *p = static_cast<ICredentialProviderCredential2*>(this); AddRef(); return S_OK;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return ++refs; }
    IFACEMETHODIMP_(ULONG) Release() override { long n = --refs; if (!n) delete this; return n; }
    IFACEMETHODIMP Advise(ICredentialProviderCredentialEvents*) override { return S_OK; }
    IFACEMETHODIMP UnAdvise() override { return S_OK; }
    IFACEMETHODIMP SetSelected(BOOL* now) override { if (!now) return E_POINTER; *now = ok.there(); return S_OK; }
    IFACEMETHODIMP SetDeselected() override { return S_OK; }
    IFACEMETHODIMP GetFieldState(DWORD f, CREDENTIAL_PROVIDER_FIELD_STATE* s, CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE* i) override {
        if (f || !s || !i) return E_INVALIDARG; *s = CPFS_DISPLAY_IN_SELECTED_TILE; *i = CPFIS_NONE; return S_OK;
    }
    IFACEMETHODIMP GetStringValue(DWORD f, LPWSTR* s) override { if (f || !s) return E_INVALIDARG; return copy(L"Nova", s); }
    IFACEMETHODIMP GetBitmapValue(DWORD, HBITMAP*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetCheckboxValue(DWORD, BOOL*, LPWSTR*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetSubmitButtonValue(DWORD, DWORD*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetComboBoxValueCount(DWORD, DWORD*, DWORD*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetComboBoxValueAt(DWORD, DWORD, LPWSTR*) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetStringValue(DWORD, LPCWSTR) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetCheckboxValue(DWORD, BOOL) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetComboBoxSelectedValue(DWORD, DWORD) override { return E_NOTIMPL; }
    IFACEMETHODIMP CommandLinkClicked(DWORD) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetUserSid(LPWSTR* s) override { if (!s) return E_POINTER; return copy(owner_sid().c_str(), s); }   // under the owner's picture
    IFACEMETHODIMP GetSerialization(CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE* r, CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION* s, LPWSTR* text, CREDENTIAL_PROVIDER_STATUS_ICON* icon) override {
        if (!r || !s) return E_POINTER;
        *r = CPGSR_NO_CREDENTIAL_NOT_FINISHED; ZeroMemory(s, sizeof *s); if (text) *text = nullptr; if (icon) *icon = CPSI_NONE;
        if (!ok.take() || switched_off() || !session_locked_by_owner()) return S_OK;
        try {
            std::wstring d, u; Password p; ULONG id = 0; BYTE* b = nullptr; DWORD n = 0;
            if (!owner_name(d, u) || !p.read() || !p.protect()) { note(L"no password stored or not readable"); return S_OK; }
            HRESULT h = negotiate(&id); if (SUCCEEDED(h)) h = pack(d, u, p, cpus, &b, &n);
            if (FAILED(h)) { note(L"could not build the sign-in"); return S_OK; }
            s->ulAuthenticationPackage = id; s->clsidCredentialProvider = CLSID_Nova; s->rgbSerialization = b; s->cbSerialization = n;
            *r = CPGSR_RETURN_CREDENTIAL_FINISHED; note(L"sign-in handed to Windows"); return S_OK;
        } catch (...) { return S_OK; }   // out of memory: the normal sign-in is still there
    }
    IFACEMETHODIMP ReportResult(NTSTATUS st, NTSTATUS, LPWSTR* text, CREDENTIAL_PROVIDER_STATUS_ICON* icon) override {
        if (text) *text = nullptr; if (icon) *icon = CPSI_NONE;
        if (st < 0) {   // most likely the password was changed: do not run into the account lockout
            DWORD one = 1; RegSetKeyValueW(HKEY_LOCAL_MACHINE, KEY, L"Off", REG_DWORD, &one, sizeof one);
            wchar_t b[80]; swprintf_s(b, L"refused by Windows, 0x%08lX; switched off", (unsigned long)st); note(b);
        } else note(L"unlocked");
        return S_OK;
    }
    static HRESULT copy(const wchar_t* t, LPWSTR* o) {
        size_t n = (wcslen(t) + 1) * sizeof(wchar_t); *o = (LPWSTR)CoTaskMemAlloc(n); if (!*o) return E_OUTOFMEMORY; memcpy(*o, t, n); return S_OK;
    }
};

class Provider : public ICredentialProvider {
    std::atomic<long> refs{1}; CREDENTIAL_PROVIDER_USAGE_SCENARIO cpus = CPUS_INVALID; Approval ok;
    ICredentialProviderEvents* ev = nullptr; UINT_PTR ctx = 0; HANDLE stop = nullptr, thread = nullptr; Bubble box; ULONGLONG recall = 0;   // recall: when to take back an approval that was not used

    bool wait(HANDLE pipe, OVERLAPPED& o, BOOL now, DWORD ms) {   // true when the pending read, write or connect is done
        if (now) return true;
        DWORD e = GetLastError(); if (e == ERROR_PIPE_CONNECTED) return true; if (e != ERROR_IO_PENDING) return false;
        HANDLE w[] = {stop, o.hEvent}; 
        for (int s = 1; ms == INFINITE && WaitForMultipleObjects(2, w, FALSE, 1000) == WAIT_TIMEOUT; s++) {
            if (s == 5) starts(false);   // alive for 5 seconds
            if (recall && GetTickCount64() > recall) { recall = 0; ev->CredentialsChanged(ctx); }   // no empty tile in front of the PIN
        }
        DWORD r = WaitForMultipleObjects(2, w, FALSE, ms), n;
        if (r != WAIT_OBJECT_0 + 1) { CancelIoEx(pipe, &o); GetOverlappedResult(pipe, &o, &n, TRUE); return false; }   // the kernel must be done with o
        return GetOverlappedResult(pipe, &o, &n, FALSE) != 0;
    }
    void serve(HANDLE pipe, HANDLE event, std::vector<BYTE>& b) {
        OVERLAPPED o = {}; o.hEvent = event;
        if (!wait(pipe, o, ConnectNamedPipe(pipe, &o), INFINITE)) return;
        ULONG s = 0xFFFFFFFF; const char* say = "no"; bool go = false;
        if (GetNamedPipeClientSessionId(pipe, &s) && s == my_session()) {
            OVERLAPPED r = {}; r.hEvent = event; DWORD n = 0;
            if (wait(pipe, r, ReadFile(pipe, b.data(), (DWORD)b.size(), nullptr, &r), 2000) && GetOverlappedResult(pipe, &r, &n, FALSE)) {
                auto is = [&](const char* t, DWORD k) { return n >= k && !memcmp(b.data(), t, k); };
                if (n == 6 && is("unlock", 6)) {
                    if (switched_off()) say = "off";
                    else if (!session_locked_by_owner()) say = "not locked";
                    else { ok.give(); recall = GetTickCount64() + 10500; go = true; say = "ok"; }
                } else if (n == 4 && is("hide", 4)) { box.hide(); say = "ok"; }
                else if (n > 8 && is("show", 4)) {   // width and height in two bytes each, then exactly that many pixels
                    int wd = b[4] | b[5] << 8, h = b[6] | b[7] << 8;
                    if (wd <= Bubble::MAX_W && h <= Bubble::MAX_H && n == 8u + 4u * wd * h && session_locked_by_owner() && box.show(wd, h, b.data() + 8)) say = "ok";
                }
            }
        }
        OVERLAPPED a = {}; a.hEvent = event; wait(pipe, a, WriteFile(pipe, say, (DWORD)strlen(say), nullptr, &a), 2000);
        if (go) ev->CredentialsChanged(ctx);   // LogonUI asks GetCredentialCount again and then signs in
        WaitForSingleObject(stop, 200);   // the other side gets time to read the answer
        DisconnectNamedPipe(pipe);
    }
    static DWORD WINAPI listen(void* self) {
        auto* p = (Provider*)self; CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        try {
            std::wstring sid = owner_sid(), name = L"\\\\.\\pipe\\NovaUnlock-" + std::to_wstring(my_session());
            // 0x12019B: read and write, without the right to create another pipe of this name
            std::wstring acl = L"D:P(A;;GA;;;SY)(A;;0x12019B;;;" + sid + L")"; SECURITY_ATTRIBUTES sa = {sizeof sa, nullptr, FALSE};
            std::vector<BYTE> room(9 + 4 * Bubble::MAX_W * Bubble::MAX_H); Handle event(CreateEventW(nullptr, TRUE, FALSE, nullptr));
            if (!sid.empty() && event.h && ConvertStringSecurityDescriptorToSecurityDescriptorW(acl.c_str(), SDDL_REVISION_1, &sa.lpSecurityDescriptor, nullptr)) {
                while (WaitForSingleObject(p->stop, 0) == WAIT_TIMEOUT) {
                    Handle pipe(CreateNamedPipeW(name.c_str(), PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE,
                                                 PIPE_TYPE_MESSAGE | PIPE_READMODE_MESSAGE | PIPE_REJECT_REMOTE_CLIENTS, 1, 64, 64, 0, &sa));
                    if (pipe.h == INVALID_HANDLE_VALUE) { WaitForSingleObject(p->stop, 500); continue; }   // the one before is still closing
                    p->serve(pipe.h, event.h, room);
                }
                LocalFree(sa.lpSecurityDescriptor);
            }
        } catch (...) {}
        CoUninitialize(); return 0;
    }
    ~Provider() { UnAdvise(); g_refs--; }
public:
    Provider() { g_refs++; }
    IFACEMETHODIMP QueryInterface(REFIID i, void** p) override {
        if (!p) return E_POINTER; *p = nullptr; if (i != IID_IUnknown && i != IID_ICredentialProvider) return E_NOINTERFACE;
        *p = static_cast<ICredentialProvider*>(this); AddRef(); return S_OK;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return ++refs; }
    IFACEMETHODIMP_(ULONG) Release() override { long n = --refs; if (!n) delete this; return n; }
    IFACEMETHODIMP SetUsageScenario(CREDENTIAL_PROVIDER_USAGE_SCENARIO c, DWORD) override {   // Windows 10 and later also use LOGON for unlocking
        if (c != CPUS_UNLOCK_WORKSTATION && c != CPUS_LOGON) return E_NOTIMPL; cpus = c; return S_OK;
    }
    IFACEMETHODIMP SetSerialization(const CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION*) override { return E_NOTIMPL; }
    IFACEMETHODIMP Advise(ICredentialProviderEvents* e, UINT_PTR c) override {
        UnAdvise(); if (!e || cpus == CPUS_INVALID) return E_INVALIDARG;
        stop = CreateEventW(nullptr, TRUE, FALSE, nullptr); if (!stop) return S_OK;
        ev = e; ev->AddRef(); ctx = c; starts(true); thread = CreateThread(nullptr, 0, listen, this, 0, nullptr); return S_OK;
    }
    IFACEMETHODIMP UnAdvise() override {
        if (stop) SetEvent(stop);
        if (thread) {   // it can be inside CredentialsChanged, which may need this thread: keep handling messages while waiting
            DWORD i; CoWaitForMultipleHandles(COWAIT_DISPATCH_CALLS, INFINITE, 1, &thread, &i); WaitForSingleObject(thread, INFINITE); CloseHandle(thread); thread = nullptr;
        }
        box.close(); recall = 0;
        if (stop) { CloseHandle(stop); stop = nullptr; starts(false); } if (ev) { ev->Release(); ev = nullptr; } return S_OK;
    }
    IFACEMETHODIMP GetFieldDescriptorCount(DWORD* n) override { if (!n) return E_POINTER; *n = 1; return S_OK; }
    IFACEMETHODIMP GetFieldDescriptorAt(DWORD i, CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR** d) override {
        if (i || !d) return E_INVALIDARG; *d = (CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR*)CoTaskMemAlloc(sizeof **d); if (!*d) return E_OUTOFMEMORY;
        ZeroMemory(*d, sizeof **d); (*d)->cpft = CPFT_LARGE_TEXT; HRESULT h = Credential::copy(L"Nova", &(*d)->pszLabel); if (FAILED(h)) { CoTaskMemFree(*d); *d = nullptr; } return h;
    }
    IFACEMETHODIMP GetCredentialCount(DWORD* n, DWORD* def, BOOL* now) override {
        if (!n || !def || !now) return E_POINTER; bool go = ok.there();
        *n = go; *def = go ? 0 : CREDENTIAL_PROVIDER_NO_DEFAULT; *now = go; return S_OK;   // nothing to see until Nova approves
    }
    IFACEMETHODIMP GetCredentialAt(DWORD i, ICredentialProviderCredential** c) override {
        if (!c) return E_POINTER; *c = nullptr; if (i) return E_INVALIDARG;
        *c = new (std::nothrow) Credential(ok, cpus, this); return *c ? S_OK : E_OUTOFMEMORY;
    }
};

class Factory : public IClassFactory {   // static: no counting needed
public:
    IFACEMETHODIMP QueryInterface(REFIID i, void** p) override { if (!p) return E_POINTER; *p = nullptr; if (i != IID_IUnknown && i != IID_IClassFactory) return E_NOINTERFACE; *p = static_cast<IClassFactory*>(this); return S_OK; }
    IFACEMETHODIMP_(ULONG) AddRef() override { return 2; }
    IFACEMETHODIMP_(ULONG) Release() override { return 1; }
    IFACEMETHODIMP CreateInstance(IUnknown* outer, REFIID i, void** p) override {
        if (!p) return E_POINTER; *p = nullptr; if (outer) return CLASS_E_NOAGGREGATION;
        auto* x = new (std::nothrow) Provider(); if (!x) return E_OUTOFMEMORY; HRESULT h = x->QueryInterface(i, p); x->Release(); return h;
    }
    IFACEMETHODIMP LockServer(BOOL on) override { on ? g_refs++ : g_refs--; return S_OK; }
};
static Factory g_factory;

STDAPI DllCanUnloadNow() { return g_refs == 0 ? S_OK : S_FALSE; }
STDAPI DllGetClassObject(REFCLSID c, REFIID i, void** p) { if (!p) return E_POINTER; *p = nullptr; return c == CLSID_Nova && !crashes() ? g_factory.QueryInterface(i, p) : CLASS_E_CLASSNOTAVAILABLE; }
BOOL WINAPI DllMain(HINSTANCE h, DWORD why, void*) { if (why == DLL_PROCESS_ATTACH) DisableThreadLibraryCalls(h); return TRUE; }

// Runs the add-on outside the sign-in screen: every call Windows makes, the pipe, and whether Windows accepts the form of the sign-in. Built and run by build.cmd.
// test.exe test.dll: build without lock check, with a user that does not exist. test.exe NovaUnlock.dll real: the real one, which must refuse because this session is not locked.
#include <windows.h>
#include <credentialprovider.h>
#include <ntsecapi.h>
#include <stdio.h>
#include <string>
#define CHECK(x) do { if (!(x)) { printf("FAILED line %d: %s (error %lu)\n", __LINE__, #x, GetLastError()); exit(1); } } while (0)
static const CLSID C = {0x5b8c0c3e, 0x6e0b, 0x4e0d, {0x9b, 0x57, 0x3c, 0x1e, 0x5a, 0x7d, 0x42, 0xf1}};
struct Events : ICredentialProviderEvents {
    HANDLE hit = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    IFACEMETHODIMP QueryInterface(REFIID, void** p) override { *p = this; return S_OK; } IFACEMETHODIMP_(ULONG) AddRef() override { return 2; } IFACEMETHODIMP_(ULONG) Release() override { return 1; }
    IFACEMETHODIMP CredentialsChanged(UINT_PTR c) override { CHECK(c == 77); SetEvent(hit); return S_OK; }
};
static std::string picture(int w, int h, int bytes) { std::string s = "show"; for (int x : {w, h}) { s += (char)(x & 255); s += (char)(x >> 8); } return s + std::string(bytes, '~'); }
static bool box() { Sleep(60); HWND h = FindWindowW(L"NovaBubble", nullptr); return h && IsWindowVisible(h); }
static std::string send(const std::string& text) {
    DWORD s; ProcessIdToSessionId(GetCurrentProcessId(), &s); std::wstring n = L"\\\\.\\pipe\\NovaUnlock-" + std::to_wstring(s); HANDLE h = INVALID_HANDLE_VALUE;
    for (int i = 0; i < 40 && h == INVALID_HANDLE_VALUE; i++) { h = CreateFileW(n.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING, 0, nullptr); if (h == INVALID_HANDLE_VALUE) Sleep(50); }
    if (h == INVALID_HANDLE_VALUE) return "no pipe";
    DWORD k; char b[64] = {}; if (text.size()) CHECK(WriteFile(h, text.data(), (DWORD)text.size(), &k, nullptr)); if (!ReadFile(h, b, 63, &k, nullptr)) b[0] = 0; CloseHandle(h); return b;
}
int wmain(int n, wchar_t** a) {
    CHECK(n >= 2); bool real = n > 2; CHECK(SUCCEEDED(CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED)));
    HMODULE m = LoadLibraryW(a[1]); CHECK(m); auto get = (HRESULT(STDAPICALLTYPE*)(REFCLSID, REFIID, void**))GetProcAddress(m, "DllGetClassObject"); auto idle = (HRESULT(STDAPICALLTYPE*)())GetProcAddress(m, "DllCanUnloadNow"); CHECK(get && idle);
    IClassFactory* f; CHECK(get(C, IID_IClassFactory, (void**)&f) == S_OK); Events ev; DWORD cnt, def; BOOL now;
    if (n > 2 && !wcscmp(a[2], L"hold")) {   // for trying overlay.py against it
        ICredentialProvider* p; CHECK(f->CreateInstance(nullptr, IID_ICredentialProvider, (void**)&p) == S_OK && p->SetUsageScenario(CPUS_LOGON, 0) == S_OK && p->Advise(&ev, 77) == S_OK); Sleep(9000); p->UnAdvise(); p->Release(); return 0;
    }
    for (int round = 0; round < 3; round++) {
        ICredentialProvider* p; CHECK(f->CreateInstance(nullptr, IID_ICredentialProvider, (void**)&p) == S_OK);
        CHECK(p->SetUsageScenario(CPUS_CREDUI, 0) == E_NOTIMPL && p->SetUsageScenario(CPUS_CHANGE_PASSWORD, 0) == E_NOTIMPL && p->SetUsageScenario(CPUS_PLAP, 0) == E_NOTIMPL);   // no administrator prompts
        CHECK(p->SetUsageScenario(round ? CPUS_LOGON : CPUS_UNLOCK_WORKSTATION, 0) == S_OK && p->Advise(&ev, 77) == S_OK);
        CHECK(p->GetCredentialCount(&cnt, &def, &now) == S_OK && !cnt && !now && def == CREDENTIAL_PROVIDER_NO_DEFAULT);
        CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR* d; CHECK(p->GetFieldDescriptorCount(&cnt) == S_OK && cnt == 1 && p->GetFieldDescriptorAt(0, &d) == S_OK && p->GetFieldDescriptorAt(1, &d) != S_OK);
        if (real && send("unlock") == "no pipe") { puts("not installed: no pipe, nothing listens"); CHECK(p->UnAdvise() == S_OK); p->Release(); continue; }
        CHECK(send("unlocked") == "no" && send("UNLOCK") == "no" && send("unlock plus a much longer text than fits") == "no" && send("") == "no");   // the last one says nothing for 2 s
        ICredentialProviderCredential* c; CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE r; CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION s; LPWSTR t; CREDENTIAL_PROVIDER_STATUS_ICON ic;
        CHECK(p->GetCredentialAt(0, &c) == S_OK && c->GetSerialization(&r, &s, &t, &ic) == S_OK && r == CPGSR_NO_CREDENTIAL_NOT_FINISHED && !s.rgbSerialization); c->Release();   // not approved
        for (auto& bad : {picture(100, 20, 7999), picture(100, 20, 8001), picture(0, 20, 0), picture(0, 0, 4), picture(5000, 1, 20000), picture(65535, 65535, 100), std::string("show"), std::string("hide!")}) CHECK(send(bad) == "no" && !box());
        CHECK(send(picture(1800, 200, 1800 * 200 * 4)) == (real ? "no" : "ok") && box() == !real); CHECK(send("hide") == "ok" && !box());
        std::string said = send("unlock");
        if (real) { printf("answer while not locked: %s\n", said.c_str()); CHECK(said == "not locked" || said == "off"); CHECK(p->GetCredentialCount(&cnt, &def, &now) == S_OK && !cnt && !now); }
        else {
            CHECK(said == "ok" && WaitForSingleObject(ev.hit, 2000) == WAIT_OBJECT_0 && p->GetCredentialCount(&cnt, &def, &now) == S_OK && cnt == 1 && now && def == 0);
            CHECK(p->GetCredentialAt(0, &c) == S_OK && c->SetSelected(&now) == S_OK && now); CHECK(c->GetSerialization(&r, &s, &t, &ic) == S_OK && r == CPGSR_RETURN_CREDENTIAL_FINISHED && s.clsidCredentialProvider == C);
            HANDLE l; LSA_STRING o = {4, 5, (char*)"Test"}; TOKEN_SOURCE src = {"Test", {}}; void* prof = nullptr; ULONG np; LUID id; HANDLE tok = nullptr; QUOTA_LIMITS q; NTSTATUS sub = 0; CHECK(!LsaConnectUntrusted(&l));
            // LsaLogonUser wants real pointers
            auto* k = (KERB_INTERACTIVE_UNLOCK_LOGON*)s.rgbSerialization; for (UNICODE_STRING* u : {&k->Logon.LogonDomainName, &k->Logon.UserName, &k->Logon.Password}) { CHECK((size_t)u->Buffer + u->Length <= s.cbSerialization); u->Buffer = (PWSTR)(s.rgbSerialization + (size_t)u->Buffer); }
            CHECK(k->Logon.MessageType == (round ? KerbInteractiveLogon : KerbWorkstationUnlockLogon)); k->Logon.MessageType = KerbInteractiveLogon;
            NTSTATUS st = LsaLogonUser(l, &o, Interactive, s.ulAuthenticationPackage, s.rgbSerialization, s.cbSerialization, nullptr, &src, &prof, &np, &id, &tok, &q, &sub);
            printf("Windows about the made-up user: 0x%08lX\n", (unsigned long)st); CHECK((unsigned long)st == 0xC000006D);   // "wrong name or password": the form was understood
            LsaDeregisterLogonProcess(l); CoTaskMemFree(s.rgbSerialization);
            CHECK(c->GetSerialization(&r, &s, &t, &ic) == S_OK && r == CPGSR_NO_CREDENTIAL_NOT_FINISHED); c->Release();   // one approval, one attempt
            CHECK(p->GetCredentialCount(&cnt, &def, &now) == S_OK && !cnt);
        }
        if (!real && !round) { ResetEvent(ev.hit); CHECK(send("unlock") == "ok" && WaitForSingleObject(ev.hit, 2000) == WAIT_OBJECT_0 && WaitForSingleObject(ev.hit, 13000) == WAIT_OBJECT_0 && p->GetCredentialCount(&cnt, &def, &now) == S_OK && !cnt); }   // not used: the tile goes away again
        if (!real) CHECK(send(picture(60, 20, 4800)) == "ok" && box());
        ULONGLONG at = GetTickCount64(); CHECK(p->UnAdvise() == S_OK && GetTickCount64() - at < 1500 && !box()); p->Release();
    }
    CHECK(idle() == S_OK); puts("unlock add-on ok"); return 0;
}

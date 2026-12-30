// Phone Remote credential provider: lets the Windows sign-in screen accept an unlock that
// was approved on a paired phone. It adds nothing visible and never replaces or filters the
// normal PIN/password options. Until an unlock arrives it reports zero tiles.
#define WIN32_LEAN_AND_MEAN
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <initguid.h>
#include <credentialprovider.h>
#include <ntsecapi.h>
#include <sddl.h>
#include <shlwapi.h>
#include <wincred.h>
#include <new>
#include <string>

// {8C5C7D0E-3B1F-4E57-9A52-6D2F0B7E41C9}
DEFINE_GUID(CLSID_PhoneRemote, 0x8c5c7d0e, 0x3b1f, 0x4e57, 0x9a, 0x52, 0x6d, 0x2f, 0x0b, 0x7e, 0x41, 0xc9);

static LONG g_refs = 0;
static HMODULE g_mod;
static const DWORD kMagic = 0x31524850;

struct Secret {  // account and password for one attempt, wiped after use
    std::wstring user;
    WCHAR pw[257] = {};
    bool valid = false;
    void clear() { SecureZeroMemory(pw, sizeof pw); user.clear(); valid = false; }
    ~Secret() { clear(); }
};

static HRESULT dupStr(const wchar_t* s, PWSTR* out) { return SHStrDupW(s, out); }

// Builds the packed KERB_INTERACTIVE_UNLOCK_LOGON buffer that LSA expects.
static HRESULT pack(const Secret& s, CREDENTIAL_PROVIDER_USAGE_SCENARIO us, BYTE** out, DWORD* outLen) {
    std::wstring dom, name = s.user;
    size_t i = s.user.find(L'\\');
    if (i != std::wstring::npos) { dom = s.user.substr(0, i); name = s.user.substr(i + 1); }
    WCHAR plain[257], prot[1024];
    wcscpy(plain, s.pw);
    DWORD n = ARRAYSIZE(prot); (void)n;
    CRED_PROTECTION_TYPE kind;
#ifdef NO_CREDPROTECT  // only for the simulated test: Wine has no CredProtectW
    BOOL ok = FALSE; (void)kind;
#else
    BOOL ok = CredProtectW(FALSE, plain, (DWORD)wcslen(plain) + 1, prot, &n, &kind);
#endif
    if (!ok) { wcscpy(prot, plain); }  // LSA accepts either form
    SecureZeroMemory(plain, sizeof plain);
    size_t pwLen = wcslen(prot) * 2, dl = dom.size() * 2, nl = name.size() * 2;
    DWORD total = (DWORD)(sizeof(KERB_INTERACTIVE_UNLOCK_LOGON) + dl + nl + pwLen);
    BYTE* b = (BYTE*)CoTaskMemAlloc(total);
    if (!b) { SecureZeroMemory(prot, sizeof prot); return E_OUTOFMEMORY; }
    ZeroMemory(b, total);
    auto* k = (KERB_INTERACTIVE_UNLOCK_LOGON*)b;
    k->Logon.MessageType = us == CPUS_UNLOCK_WORKSTATION ? KerbWorkstationUnlockLogon : KerbInteractiveLogon;
    BYTE* p = b + sizeof(*k);
    auto put = [&](LSA_UNICODE_STRING& u, const void* src, size_t len) {
        u.Length = u.MaximumLength = (USHORT)len;
        u.Buffer = (PWSTR)(p - b);  // offsets, not pointers
        memcpy(p, src, len);
        p += len;
    };
    put(k->Logon.LogonDomainName, dom.data(), dl);
    put(k->Logon.UserName, name.data(), nl);
    put(k->Logon.Password, prot, pwLen);
    SecureZeroMemory(prot, sizeof prot);
    *out = b;
    *outLen = total;
    return S_OK;
}

static HRESULT negotiatePackage(ULONG* id) {
    HANDLE lsa;
    NTSTATUS st = LsaConnectUntrusted(&lsa);
    if (st < 0) return HRESULT_FROM_NT(st);
    char nm[] = "Negotiate";
    LSA_STRING s = {(USHORT)strlen(nm), (USHORT)sizeof nm, nm};
    NTSTATUS st2;
    st = LsaLookupAuthenticationPackage(lsa, &s, id);
    st2 = LsaDeregisterLogonProcess(lsa);
    (void)st2;
    return st < 0 ? HRESULT_FROM_NT(st) : S_OK;
}

enum { F_TITLE, F_STATUS, F_COUNT };

class Credential final : public ICredentialProviderCredential2 {
    LONG ref_ = 1;
    Secret sec_;
    CREDENTIAL_PROVIDER_USAGE_SCENARIO us_;
    std::wstring sid_;
public:
    Credential(const Secret& s, CREDENTIAL_PROVIDER_USAGE_SCENARIO us) : us_(us) {
        InterlockedIncrement(&g_refs);
        sec_.user = s.user; wcscpy(sec_.pw, s.pw); sec_.valid = true;
        BYTE sid[SECURITY_MAX_SID_SIZE]; DWORD n = sizeof sid; WCHAR dom[256]; DWORD d = 256; SID_NAME_USE use;
        if (LookupAccountNameW(nullptr, s.user.c_str(), sid, &n, dom, &d, &use)) {
            LPWSTR t; if (ConvertSidToStringSidW(sid, &t)) { sid_ = t; LocalFree(t); }
        }
    }
    ~Credential() { InterlockedDecrement(&g_refs); }
    IFACEMETHODIMP QueryInterface(REFIID r, void** o) override {
        if (r == IID_IUnknown || r == IID_ICredentialProviderCredential || r == IID_ICredentialProviderCredential2) { *o = this; AddRef(); return S_OK; }
        *o = nullptr; return E_NOINTERFACE;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&ref_); }
    IFACEMETHODIMP_(ULONG) Release() override { LONG r = InterlockedDecrement(&ref_); if (!r) delete this; return r; }
    IFACEMETHODIMP Advise(ICredentialProviderCredentialEvents*) override { return S_OK; }
    IFACEMETHODIMP UnAdvise() override { return S_OK; }
    IFACEMETHODIMP SetSelected(BOOL* a) override { *a = sec_.valid; return S_OK; }
    IFACEMETHODIMP SetDeselected() override { return S_OK; }
    IFACEMETHODIMP GetFieldState(DWORD f, CREDENTIAL_PROVIDER_FIELD_STATE* s, CREDENTIAL_PROVIDER_FIELD_INTERACTIVE_STATE* i) override {
        if (f >= F_COUNT) return E_INVALIDARG;
        *s = f == F_TITLE ? CPFS_DISPLAY_IN_BOTH : CPFS_DISPLAY_IN_SELECTED_TILE; *i = CPFIS_NONE; return S_OK;
    }
    IFACEMETHODIMP GetStringValue(DWORD f, PWSTR* v) override {
        if (f >= F_COUNT) return E_INVALIDARG;
        return dupStr(f == F_TITLE ? L"Phone Remote" : L"Unlocking from your phone", v);
    }
    IFACEMETHODIMP GetBitmapValue(DWORD, HBITMAP*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetCheckboxValue(DWORD, BOOL*, PWSTR*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetSubmitButtonValue(DWORD, DWORD*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetComboBoxValueCount(DWORD, DWORD*, DWORD*) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetComboBoxValueAt(DWORD, DWORD, PWSTR*) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetStringValue(DWORD, PCWSTR) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetCheckboxValue(DWORD, BOOL) override { return E_NOTIMPL; }
    IFACEMETHODIMP SetComboBoxSelectedValue(DWORD, DWORD) override { return E_NOTIMPL; }
    IFACEMETHODIMP CommandLinkClicked(DWORD) override { return E_NOTIMPL; }
    IFACEMETHODIMP GetSerialization(CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE* r, CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION* c,
                                    PWSTR* txt, CREDENTIAL_PROVIDER_STATUS_ICON* ic) override {
        *r = CPGSR_NO_CREDENTIAL_NOT_FINISHED; *txt = nullptr; *ic = CPSI_NONE; ZeroMemory(c, sizeof *c);
        if (!sec_.valid) return S_OK;  // one attempt per approval, so a wrong password can never loop
        ULONG pkg = 0;
        HRESULT hr = negotiatePackage(&pkg);
        if (SUCCEEDED(hr)) hr = pack(sec_, us_, &c->rgbSerialization, &c->cbSerialization);
        sec_.clear();
        if (FAILED(hr)) return hr;
        c->ulAuthenticationPackage = pkg;
        c->clsidCredentialProvider = CLSID_PhoneRemote;
        *r = CPGSR_RETURN_CREDENTIAL_FINISHED;
        return S_OK;
    }
    IFACEMETHODIMP ReportResult(NTSTATUS st, NTSTATUS, PWSTR* txt, CREDENTIAL_PROVIDER_STATUS_ICON* ic) override {
        *txt = nullptr; *ic = CPSI_NONE;
        if (st < 0) { *ic = CPSI_ERROR; return dupStr(L"The password saved in Phone Remote was not accepted. Sign in as usual, then set up unlock again.", txt); }
        return S_OK;
    }
    IFACEMETHODIMP GetUserSid(PWSTR* s) override {
        *s = nullptr; if (sid_.empty()) return S_FALSE; return dupStr(sid_.c_str(), s);
    }
};

// Shared by the provider and its listener thread; outlives whichever finishes first.
struct Channel {
    LONG ref = 1;
    CRITICAL_SECTION cs;
    HANDLE stop;
    Secret pending;
    ICredentialProviderEvents* events = nullptr;
    UINT_PTR ctx = 0;
    Channel() { InitializeCriticalSection(&cs); stop = CreateEventW(nullptr, TRUE, FALSE, nullptr); InterlockedIncrement(&g_refs); }
    ~Channel() { if (events) events->Release(); CloseHandle(stop); DeleteCriticalSection(&cs); InterlockedDecrement(&g_refs); }
    void add() { InterlockedIncrement(&ref); }
    void drop() { if (!InterlockedDecrement(&ref)) delete this; }
};

static bool waitIo(HANDLE h, OVERLAPPED* o, HANDLE stop, DWORD ms, DWORD* n) {
    HANDLE w[2] = {stop, o->hEvent};
    if (WaitForMultipleObjects(2, w, FALSE, ms) != WAIT_OBJECT_0 + 1) { CancelIoEx(h, o); GetOverlappedResult(h, o, n, TRUE); return false; }
    return GetOverlappedResult(h, o, n, FALSE);
}

static bool parse(const BYTE* b, DWORD n, Secret* s) {
    if (n < 8 || memcmp(b, &kMagic, 4)) return false;
    WORD u, p; memcpy(&u, b + 4, 2); memcpy(&p, b + 6, 2);
    if (!u || u > 512 || !p || p > 256 || n != 8 + 2u * u + 2u * p) return false;
    s->user.assign((const wchar_t*)(b + 8), u);
    memcpy(s->pw, b + 8 + 2 * u, 2 * p); s->pw[p] = 0;
    s->valid = true;
    return true;
}

static DWORD WINAPI listener(void* arg) {
    auto* c = (Channel*)arg;
    HMODULE self = nullptr;
    GetModuleHandleExW(GET_MODULE_HANDLE_EX_FLAG_FROM_ADDRESS, (LPCWSTR)&listener, &self);
    DWORD ses = 0; ProcessIdToSessionId(GetCurrentProcessId(), &ses);
    std::wstring name = L"\\\\.\\pipe\\PhoneRemoteUnlock-" + std::to_wstring(ses);
    // Owned by SYSTEM (the agent checks this). Signed-in users may only read and write; network logons are refused.
    PSECURITY_DESCRIPTOR sd = nullptr;
    ConvertStringSecurityDescriptorToSecurityDescriptorW(L"O:SYG:SYD:(D;;GA;;;NU)(A;;GA;;;SY)(A;;0x12019b;;;IU)", SDDL_REVISION_1, &sd, nullptr);
    SECURITY_ATTRIBUTES sa = {sizeof sa, sd, FALSE};
    OVERLAPPED o = {}; o.hEvent = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    while (sd && WaitForSingleObject(c->stop, 0) == WAIT_TIMEOUT) {
        HANDLE h = CreateNamedPipeW(name.c_str(), PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE,
                                    PIPE_TYPE_MESSAGE | PIPE_READMODE_MESSAGE | PIPE_REJECT_REMOTE_CLIENTS, 1, 16, 4096, 0, &sa);
        if (h == INVALID_HANDLE_VALUE) { WaitForSingleObject(c->stop, 300); continue; }  // an earlier screen is still closing
        DWORD n = 0; bool got = false;
        ResetEvent(o.hEvent);
        BOOL ok = ConnectNamedPipe(h, &o);
        DWORD e = GetLastError();
        if (ok || e == ERROR_PIPE_CONNECTED || (e == ERROR_IO_PENDING && waitIo(h, &o, c->stop, INFINITE, &n))) {
            BYTE buf[2048];
            ResetEvent(o.hEvent);
            if ((ReadFile(h, buf, sizeof buf, nullptr, &o) || GetLastError() == ERROR_IO_PENDING) && waitIo(h, &o, c->stop, 3000, &n)) {
                EnterCriticalSection(&c->cs);
                c->pending.clear();
                got = parse(buf, n, &c->pending);
                LeaveCriticalSection(&c->cs);
            }
            SecureZeroMemory(buf, sizeof buf);
            BYTE ack = got ? 1 : 0;
            ResetEvent(o.hEvent);
            if (WriteFile(h, &ack, 1, nullptr, &o) || GetLastError() == ERROR_IO_PENDING) waitIo(h, &o, c->stop, 1000, &n);
            // Give the agent a moment to read the answer; its close ends this read.
            ResetEvent(o.hEvent);
            BYTE x;
            if (ReadFile(h, &x, 1, nullptr, &o) || GetLastError() == ERROR_IO_PENDING) waitIo(h, &o, c->stop, 1000, &n);
        }
        DisconnectNamedPipe(h);
        CloseHandle(h);
        if (got && WaitForSingleObject(c->stop, 0) == WAIT_TIMEOUT) c->events->CredentialsChanged(c->ctx);
    }
    CloseHandle(o.hEvent);
    LocalFree(sd);
    c->drop();
    if (self) FreeLibraryAndExitThread(self, 0);
    return 0;
}

class Provider final : public ICredentialProvider {
    LONG ref_ = 1;
    CREDENTIAL_PROVIDER_USAGE_SCENARIO us_ = CPUS_INVALID;
    Channel* ch_ = nullptr;
    HANDLE th_ = nullptr;
    Credential* cred_ = nullptr;
public:
    Provider() { InterlockedIncrement(&g_refs); }
    ~Provider() { UnAdvise(); if (cred_) cred_->Release(); InterlockedDecrement(&g_refs); }
    IFACEMETHODIMP QueryInterface(REFIID r, void** o) override {
        if (r == IID_IUnknown || r == IID_ICredentialProvider) { *o = this; AddRef(); return S_OK; }
        *o = nullptr; return E_NOINTERFACE;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&ref_); }
    IFACEMETHODIMP_(ULONG) Release() override { LONG r = InterlockedDecrement(&ref_); if (!r) delete this; return r; }
    IFACEMETHODIMP SetUsageScenario(CREDENTIAL_PROVIDER_USAGE_SCENARIO us, DWORD) override {
        if (us != CPUS_LOGON && us != CPUS_UNLOCK_WORKSTATION) return E_NOTIMPL;
        us_ = us; return S_OK;
    }
    IFACEMETHODIMP SetSerialization(const CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION*) override { return E_NOTIMPL; }
    IFACEMETHODIMP Advise(ICredentialProviderEvents* e, UINT_PTR ctx) override {
        UnAdvise();
        ch_ = new (std::nothrow) Channel;
        if (!ch_) return E_OUTOFMEMORY;
        e->AddRef(); ch_->events = e; ch_->ctx = ctx;
        ch_->add();
        th_ = CreateThread(nullptr, 0, listener, ch_, 0, nullptr);
        if (!th_) ch_->drop();
        return S_OK;
    }
    IFACEMETHODIMP UnAdvise() override {
        if (!ch_) return S_OK;
        SetEvent(ch_->stop);
        if (th_) { WaitForSingleObject(th_, 1500); CloseHandle(th_); th_ = nullptr; }
        ch_->drop(); ch_ = nullptr;
        return S_OK;
    }
    IFACEMETHODIMP GetFieldDescriptorCount(DWORD* n) override { *n = F_COUNT; return S_OK; }
    IFACEMETHODIMP GetFieldDescriptorAt(DWORD i, CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR** d) override {
        if (i >= F_COUNT) return E_INVALIDARG;
        auto* f = (CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR*)CoTaskMemAlloc(sizeof(CREDENTIAL_PROVIDER_FIELD_DESCRIPTOR));
        if (!f) return E_OUTOFMEMORY;
        ZeroMemory(f, sizeof *f);
        f->dwFieldID = i; f->cpft = i == F_TITLE ? CPFT_LARGE_TEXT : CPFT_SMALL_TEXT;
        HRESULT hr = dupStr(i == F_TITLE ? L"Phone Remote" : L"Status", &f->pszLabel);
        if (FAILED(hr)) { CoTaskMemFree(f); return hr; }
        *d = f; return S_OK;
    }
    IFACEMETHODIMP GetCredentialCount(DWORD* n, DWORD* def, BOOL* automatic) override {
        *n = 0; *def = CREDENTIAL_PROVIDER_NO_DEFAULT; *automatic = FALSE;
        if (cred_) { cred_->Release(); cred_ = nullptr; }
        if (!ch_) return S_OK;
        EnterCriticalSection(&ch_->cs);
        if (ch_->pending.valid) { cred_ = new (std::nothrow) Credential(ch_->pending, us_); ch_->pending.clear(); }
        LeaveCriticalSection(&ch_->cs);
        if (cred_) { *n = 1; *def = 0; *automatic = TRUE; }
        return S_OK;
    }
    IFACEMETHODIMP GetCredentialAt(DWORD i, ICredentialProviderCredential** c) override {
        if (i || !cred_) return E_INVALIDARG;
        return cred_->QueryInterface(IID_ICredentialProviderCredential, (void**)c);
    }
};

class Factory final : public IClassFactory {
public:
    IFACEMETHODIMP QueryInterface(REFIID r, void** o) override {
        if (r == IID_IUnknown || r == IID_IClassFactory) { *o = this; return S_OK; }
        *o = nullptr; return E_NOINTERFACE;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return 2; }
    IFACEMETHODIMP_(ULONG) Release() override { return 1; }
    IFACEMETHODIMP CreateInstance(IUnknown* outer, REFIID r, void** o) override {
        *o = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        auto* p = new (std::nothrow) Provider;
        if (!p) return E_OUTOFMEMORY;
        HRESULT hr = p->QueryInterface(r, o);
        p->Release();
        return hr;
    }
    IFACEMETHODIMP LockServer(BOOL l) override { l ? InterlockedIncrement(&g_refs) : InterlockedDecrement(&g_refs); return S_OK; }
};
static Factory g_factory;

STDAPI DllGetClassObject(REFCLSID c, REFIID r, void** o) {
    if (c != CLSID_PhoneRemote) { *o = nullptr; return CLASS_E_CLASSNOTAVAILABLE; }
    return g_factory.QueryInterface(r, o);
}
STDAPI DllCanUnloadNow() { return g_refs ? S_FALSE : S_OK; }
BOOL WINAPI DllMain(HINSTANCE h, DWORD why, void*) {
    if (why == DLL_PROCESS_ATTACH) { g_mod = h; DisableThreadLibraryCalls(h); }
    return TRUE;
}

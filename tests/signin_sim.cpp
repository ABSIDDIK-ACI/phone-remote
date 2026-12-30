// Plays the part of the Windows sign-in screen: loads the DLL, waits for an unlock, reads the packed logon.
#define _WIN32_WINNT 0x0A00
#include <windows.h>
#include <initguid.h>
#include <credentialprovider.h>
#include <ntsecapi.h>
#include <stdio.h>
DEFINE_GUID(CL, 0x8c5c7d0e, 0x3b1f, 0x4e57, 0x9a, 0x52, 0x6d, 0x2f, 0x0b, 0x7e, 0x41, 0xc9);
struct Ev : ICredentialProviderEvents { HANDLE h; LONG r=1; HRESULT __stdcall QueryInterface(REFIID,void**o)override{*o=this;return S_OK;} ULONG __stdcall AddRef()override{return ++r;} ULONG __stdcall Release()override{return --r;}
 HRESULT __stdcall CredentialsChanged(UINT_PTR c)override{ if(c==77) SetEvent(h); return S_OK;} };
#define CK(x) do{ if(!(x)){ printf("FAIL %s\n",#x); fflush(stdout); ExitProcess(1);} }while(0)
int main(int argc,char**argv){ setvbuf(stdout,0,_IONBF,0); CoInitialize(0);
 HMODULE m=LoadLibraryA(argv[1]); CK(m);
 auto g=(HRESULT(__stdcall*)(REFCLSID,REFIID,void**))(void*)GetProcAddress(m,"DllGetClassObject"); auto un=(HRESULT(__stdcall*)())(void*)GetProcAddress(m,"DllCanUnloadNow"); CK(g&&un);
 int rounds=argc>2?atoi(argv[2]):1; Ev ev; ev.h=CreateEventA(0,0,0,0);
 IClassFactory*f; CK(g(CL,IID_IClassFactory,(void**)&f)==S_OK); ICredentialProvider*p; CK(f->CreateInstance(0,IID_ICredentialProvider,(void**)&p)==S_OK);
 CK(p->SetUsageScenario(CPUS_CREDUI,0)==E_NOTIMPL); CK(p->SetUsageScenario(CPUS_LOGON,0)==S_OK);
 // open and close the screen a few times first, as locking repeatedly would
 for(int i=0;i<20;i++){ CK(p->Advise(&ev,77)==S_OK); CK(p->UnAdvise()==S_OK);} CK(ev.r==1);
 CK(p->Advise(&ev,77)==S_OK); DWORD n,d; BOOL a; CK(p->GetCredentialCount(&n,&d,&a)==S_OK && n==0 && !a); printf("READY\n");
 for(int k=0;k<rounds;k++){ CK(WaitForSingleObject(ev.h,30000)==0); CK(p->GetCredentialCount(&n,&d,&a)==S_OK && n==1 && d==0 && a);
  ICredentialProviderCredential*c; CK(p->GetCredentialAt(0,&c)==S_OK); ICredentialProviderCredential2*c2; CK(c->QueryInterface(IID_ICredentialProviderCredential2,(void**)&c2)==S_OK); PWSTR sid=0; c2->GetUserSid(&sid); printf("SID %ls\n",sid?sid:L"none"); c2->Release();
  CREDENTIAL_PROVIDER_GET_SERIALIZATION_RESPONSE r; CREDENTIAL_PROVIDER_CREDENTIAL_SERIALIZATION s; PWSTR t; CREDENTIAL_PROVIDER_STATUS_ICON ic; HRESULT hr=c->GetSerialization(&r,&s,&t,&ic); printf("SER hr=%lx r=%d\n",(long)hr,r);
  if(hr==S_OK){ CK(r==CPGSR_RETURN_CREDENTIAL_FINISHED && s.clsidCredentialProvider==CL); auto*q=(KERB_INTERACTIVE_UNLOCK_LOGON*)s.rgbSerialization; auto pr=[&](const char*l,LSA_UNICODE_STRING&u){ WCHAR w[600]={0}; memcpy(w,s.rgbSerialization+(size_t)u.Buffer,u.Length); char o[1800]; WideCharToMultiByte(CP_UTF8,0,w,-1,o,1800,0,0); printf("%s %s\n",l,o);};
   printf("PKG %lu\n",s.ulAuthenticationPackage); pr("DOM",q->Logon.LogonDomainName); pr("USER",q->Logon.UserName); pr("PW",q->Logon.Password); }
  CK(c->GetSerialization(&r,&s,&t,&ic)==S_OK && r==CPGSR_NO_CREDENTIAL_NOT_FINISHED); // single use
  c->Release(); CK(p->GetCredentialCount(&n,&d,&a)==S_OK && n==0); }
 CK(p->UnAdvise()==S_OK); CK(p->Release()==0); f->Release(); Sleep(200); CK(un()==S_OK); FreeLibrary(m); printf("DONE\n"); return 0; }

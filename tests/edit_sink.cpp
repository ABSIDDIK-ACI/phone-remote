// A plain text box that saves its contents twice a second, to check what was really typed.
#include <windows.h>
#include <stdio.h>
static HWND e; LRESULT CALLBACK P(HWND h,UINT m,WPARAM w,LPARAM l){ if(m==WM_SETFOCUS){SetFocus(e);return 0;} if(m==WM_KILLFOCUS||m==WM_ACTIVATE){FILE*f=fopen("Z:\\tmp\\sink_ev.txt","a");fprintf(f,"%u %llu\n",m,(unsigned long long)w);fclose(f);} if(m==WM_TIMER){static char b[60000];GetWindowTextA(e,b,60000);FILE*f=fopen("Z:\\tmp\\sink.txt","wb");fputs(b,f);fclose(f);return 0;} if(m==WM_DESTROY)PostQuitMessage(0); return DefWindowProcA(h,m,w,l);}
int main(){WNDCLASSA c={};c.lpfnWndProc=P;c.lpszClassName="S";RegisterClassA(&c);HWND h=CreateWindowA("S","Notepad",WS_OVERLAPPEDWINDOW|WS_VISIBLE,40,40,700,500,0,0,0,0);RECT r;GetClientRect(h,&r);e=CreateWindowA("EDIT","",WS_CHILD|WS_VISIBLE|ES_MULTILINE|WS_VSCROLL,0,0,r.right,r.bottom,h,0,0,0);SetFocus(e);SetTimer(h,1,500,0);MSG m;while(GetMessageA(&m,0,0,0)>0){TranslateMessage(&m);DispatchMessageA(&m);}}

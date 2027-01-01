#!/bin/bash
R0=$(cd "$(dirname "$0")/.." && pwd)
# Real installer and real PC program under Wine, driven by the phone's link code.
export LC_ALL=C.UTF-8 WINEDEBUG=-all WINEDLLOVERRIDES="mscoree,mshtml=" DISPLAY=:77 PHONEREMOTE_PRINT_URL=1; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS
mkdir -p /tmp/fcw; (cd "$(dirname "$0")"; LC_ALL=C.UTF-8 javac -nowarn -cp ~/lib/json.jar -d /tmp/fcw ../android/src/com/phoneremote/app/{Proto,Files,PcFile,Sync}.java com/phoneremote/app/{FileCopy,WinFiles}.java 2>&1 | grep error)
Xvfb :77 -screen 0 1200x800x24 >/dev/null 2>&1 & X=$!; sleep 1
rm -f $HOME/.wine/drive_c/users/*/AppData/Local/PhoneRemote/url.txt
D="$HOME/.wine/drive_c/Program Files/Phone Remote"
timeout 40 wine "$R0"/out/PhoneRemoteSetup.exe /S /MODE=all; echo "setup rc $?"; ls "$D"
wine reg query 'HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers' /s /reg:64 | tr -d '\r' | grep -A1 8C5C; wine reg query 'HKLM\SOFTWARE\Classes\CLSID\{8C5C7D0E-3B1F-4E57-9A52-6D2F0B7E41C9}\InprocServer32' /reg:64 | grep -i dll; wine reg query 'HKLM\Software\Microsoft\Windows\CurrentVersion\Run' /reg:64 | grep Phone
wine notepad & sleep 2; W=$(xdotool search --name Notepad | tail -1); xdotool windowmove $W 40 40 windowsize $W 700 500 windowfocus $W
wine "$D/PhoneRemote.exe" --background & P=$!; L=$(echo $HOME/.wine/drive_c/users/*/AppData/Local/PhoneRemote | tr ' ' '\n' | grep -v Public | head -1)
for i in $(seq 30); do L=$(ls -d $HOME/.wine/drive_c/users/*/AppData/Local/PhoneRemote 2>/dev/null | head -1); [ -f "$L/url.txt" ] && break; sleep .3; done
U=$(cat "$L/url.txt"); C=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"])')
xdotool mousemove 300 300; xdotool getmouselocation
(for i in 1 2 3 4; do sleep 1; ffmpeg -loglevel error -y -f x11grab -video_size 1200x800 -i :77 -frames:v 1 /tmp/shots/wine$i.png; done) &
java -cp /tmp/e2e:$HOME/lib/json.jar com.phoneremote.app.E2E 47815 $C; xdotool getmouselocation
wine reg query 'HKLM\Software\Classes\*\shell\PhoneRemote\command' /ve /reg:64 | grep send; C=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"])'); rm -rf /tmp/wf; LC_ALL=C.UTF-8 timeout 60 java -cp /tmp/fcw:$HOME/lib/json.jar com.phoneremote.app.WinFiles 47815 $C "$U" $HOME/.wine/drive_c "$D/PhoneRemote.exe"; rm -rf $HOME/.wine/drive_c/prtest
curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/state; cat "$L/log.txt"; grep -c '"key"' "$L/config.json"
timeout 20 wine "$D/Uninstall.exe" /S; for i in $(seq 12); do sleep 1; [ -e "$D" ] || break; done; echo "after uninstall:"; ls "$D" 2>&1; wine reg query 'HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers' /s /reg:64 | grep -c 8C5C; wine reg query 'HKLM\Software\Classes\*\shell\PhoneRemote' /reg:64 2>&1 | grep -c send; ls "$L" 2>&1
wineserver -k; kill $X

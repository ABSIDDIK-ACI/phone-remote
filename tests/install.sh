#!/bin/bash
R0=$(cd "$(dirname "$0")/.." && pwd)
# Installer choices under Wine: fresh, upgrade from the previous version, switching, declined administrator prompt, removal.
export WINEPREFIX=$HOME/.wine-inst WINEDEBUG=-all WINEDLLOVERRIDES="mscoree,mshtml=" DISPLAY=:78; Xvfb :78 -screen 0 900x700x24 >/dev/null 2>&1 & X=$!; sleep 1
[ -d $WINEPREFIX ] || timeout 60 wineboot -i >/dev/null 2>&1
C=$WINEPREFIX/drive_c; PF="$C/Program Files/Phone Remote"; ME=$C/users/root/AppData/Local/Programs/"Phone Remote"; CFG=$C/users/root/AppData/Local/PhoneRemote
q() { wine reg query "$1" ${2:+/v "$2"} /reg:64 >/dev/null 2>&1 && echo 1 || echo 0; }
R='Software\Microsoft\Windows\CurrentVersion\Run'; P='HKLM\SOFTWARE\Microsoft\Windows\CurrentVersion\Authentication\Credential Providers\{8C5C7D0E-3B1F-4E57-9A52-6D2F0B7E41C9}'
f() { [ -e "$1" ] && echo 1 || echo 0; }
st() { echo "$(f "$PF/PhoneRemote.exe")$(f "$ME/PhoneRemote.exe")$(q "HKLM\\$R" PhoneRemote)$(q "HKCU\\$R" PhoneRemote)$(q "$P")$(f "$PF/PhoneRemoteUnlock.dll")$(f "$CFG/config.json")"; }
sv() { k=$(q "HKLM\\SYSTEM\\CurrentControlSet\\Services\\PhoneRemoteSignIn"); e=$(f "$PF/PhoneRemoteService.exe"); echo "$k$e"; }
ck() { g=$(st); d=${2:4:1}; [ "$(sv)" = "$d$d" ] || echo "FAIL $1: sign-in service $(sv) want $d$d"; v=$(q 'HKLM\Software\Classes\*\shell\PhoneRemote')$(q 'HKCU\Software\Classes\*\shell\PhoneRemote'); [ "$v" = "${2:2:2}" ] || echo "FAIL $1: right-click entry $v (not in versions before the sign-in service or files)"; [ "$g" = "$2" ] && echo "ok   $1" || { echo "FAIL $1: $g want $2 (all,me,runAll,runMe,signin,dll,config)"; }; }
S="$R0"/out/PhoneRemoteSetup.exe; N=/tmp/declined.exe; t() { timeout 25 wine "$@"; }
t /mnt/project-files/phone_remote/PhoneRemoteSetup.exe /S /MODE=all; mkdir -p "$CFG"; echo '{}' > "$CFG/config.json"; ck "previous version installed" 1010111 | grep -v "sign-in service"
t $N /S /MODE=me; ck "declined: for everyone stays as it was" 1010111 | grep -v "sign-in service"
t $S /S /MODE=me; ck "switch to only me keeps the pairing" 0101111
t $S /S /MODE=me /UNLOCK=0; ck "only me without unlock" 0101001
t $N /S /MODE=all; ck "declined: only me stays as it was" 0101001
t $S /S /MODE=all; ck "switch to everyone" 1010111
t $S /S; ck "running setup again keeps the choice" 1010111
t "$PF/Uninstall.exe" /S; sleep 3; ck "removed" 0000000
t $N /S /MODE=me; ck "only me without an administrator" 0101000
t $S /S /MODE=me; ck "only me, administrator added later" 0101110
mkdir -p "$CFG"; echo '{}' > "$CFG/config.json"; t "$ME/Uninstall.exe" /S; sleep 3; ck "removed" 0000000; ls "$PF" "$ME" 2>&1 | grep -v cannot
wine $S & sleep 8; ffmpeg -loglevel error -y -f x11grab -video_size 900x700 -i :78 -frames:v 1 /tmp/shots/choice.png; wineserver -k; kill $X

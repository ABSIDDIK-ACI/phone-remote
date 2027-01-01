#!/bin/bash
# The Windows program under Wine as one PC of a desk, and the Linux stand-in as the other one, in both directions.
export LC_ALL=C.UTF-8 WINEDEBUG=-all WINEDLLOVERRIDES="mscoree,mshtml=;winsqlite3=n" DISPLAY=:78 PHONEREMOTE_PRINT_URL=1 PHONEREMOTE_PORT=47951
cd "$(dirname "$0")/.."; bad=0; ck() { if eval "$1"; then echo "ok  $2"; else echo "BAD $2"; bad=1; fi; }
Xvfb :78 -screen 0 1200x800x24 >/dev/null 2>&1 & X=$!; sleep 1
rm -rf /tmp/wd; mkdir -p /tmp/wd/{r,s,c}; PR_PORT=47952 PR_ROOT=/tmp/wd/r PR_SAVE=/tmp/wd/s /tmp/devpc /tmp/wd/c > /tmp/wd/log 2>&1 & B=$!
rm -rf $HOME/.wine/drive_c/users/*/AppData/Local/PhoneRemote; cp "${EXE:-out/PhoneRemote.exe}" /tmp/wd/pr.exe
wine explorer /desktop=pr,1200x800 notepad & sleep 2
wine explorer /desktop=pr,1200x800 'Z:\tmp\wd\pr.exe' --background &
for i in $(seq 150); do L=$(ls -d $HOME/.wine/drive_c/users/*/AppData/Local/PhoneRemote 2>/dev/null | head -1); [ -f "$L/url.txt" ] && break; sleep .2; done
[ -f "$L/url.txt" ] || { echo "did not start"; wineserver -k; kill $B $X; exit 1; }
UA=$(cat "$L/url.txt"); UB=$(grep -o 'http.*' /tmp/wd/log)
api() { curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${1#*#}" --data "$3" "${1%/#*}/api/$2"; }
code() { api "$1" pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"].replace("-",""))'; }
link() { api "$1" state | python3 -c 'import json,sys;print([d["id"] for d in json.load(sys.stdin)["devices"] if d["link"] and d["via"]][0])'; }
echo "$(api "$UA" pc-add "{\"Code\":\"$(code "$UB")\",\"Addr\":\"127.0.0.1:47952\",\"Side\":\"r\"}")"; sleep 2; A=$(link "$UA"); ck '[ -n "$A" ]' "Windows program joined the other PC"
C=$(code "$UA"); (cd pc; PR_CODE=$C PR_ADDR=127.0.0.1:47951 PR_HOP=$A timeout 40 go test -count=1 -v -run HopPhone . > /tmp/wd/hop 2>&1) & H=$!
for i in $(seq 100); do grep -q 'ACT place' /tmp/wd/log && break; sleep .1; done
xdotool mousemove 700 500; sleep .2; xdotool mousemove_relative 30 20; sleep .2; xdotool click 1; xdotool click 4; xdotool key q; sleep .6; wait $H
ck "grep -q 'ACT place' /tmp/wd/log" "pointer comes in on the other PC"; ck "[ \$(grep -c 'ACT place' /tmp/wd/log) -ge 3 ]" "own mouse moves it"
ck "grep -q 'button l true' /tmp/wd/log && grep -q 'button l false' /tmp/wd/log" "click"; ck "grep -q 'scroll 0 120' /tmp/wd/log" "wheel"; ck "grep -q 'raw 81 .* true' /tmp/wd/log && grep -q 'raw 81 .* false' /tmp/wd/log" "key q"
xdotool mousemove 600 300; xdotool key ctrl+alt+BackSpace; sleep .5; N=$(grep -c 'raw\|button' /tmp/wd/log); xdotool key w; xdotool click 1; sleep .5; ck "[ $N = \$(grep -c 'raw\|button' /tmp/wd/log) ]" "Ctrl+Alt+Backspace brings it home"
# the other way round
api "$UB" pc-add "{\"Code\":\"$(code "$UA")\",\"Addr\":\"127.0.0.1:47951\",\"Side\":\"l\"}"; sleep 2; W=$(link "$UB")
(timeout 4 curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${UB#*#}" "${UB%/#*}/api/pc-screen?id=$W" > /tmp/wd/screen) & sleep 1.5
api "$UB" "pc-input?id=$W" '[{"t":"at","x":32768,"y":32768},{"t":"dn","b":"l"},{"t":"up","b":"l"},{"t":"kd","x":72,"ok":true},{"t":"kd","x":72,"ok":false},{"t":"kd","x":73,"ok":true},{"t":"kd","x":73,"ok":false}]'; sleep .5
api "$UB" "pc-input?id=$W" '[{"t":"kd","x":17,"ok":true},{"t":"kd","x":65,"ok":true},{"t":"kd","x":65,"ok":false},{"t":"kd","x":67,"ok":true},{"t":"kd","x":67,"ok":false},{"t":"kd","x":17,"ok":false}]'; sleep .7; api "$UB" "pc-input?id=$W" '[{"t":"clipget"}]'; sleep .8
ck "grep -q 'ACT clip .*hi' /tmp/wd/log" "typed into Notepad, and its copied text comes back"; ck "[ \$(stat -c %s /tmp/wd/screen) -gt 5000 ]" "screen of Windows arrives"
ffmpeg -loglevel error -y -f x11grab -video_size 1200x800 -i :78 -frames:v 1 /tmp/shots/wd.png
tail -5 "$L/log.txt"; wineserver -k; kill $B $X; [ $bad = 0 ] && echo ALL OK || echo FAILED

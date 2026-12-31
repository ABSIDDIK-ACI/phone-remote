#!/bin/bash
# Under Wine: the installed program finds a newer release on a local stand-in for GitHub, installs it and opens again.
export WINEPREFIX=$HOME/.wine-upd WINEDEBUG=-all WINEDLLOVERRIDES="mscoree,mshtml=" DISPLAY=:79 PHONEREMOTE_PRINT_URL=1 PHONEREMOTE_PORT=47877; Xvfb :79 -screen 0 900x700x24 >/dev/null 2>&1 & X=$!
W=/tmp/upd; rm -rf $W; mkdir -p $W/www/latest/download $W/www/download/v1.99.0; cp -r "$(dirname "$0")"/../{pc,installer,release} $W/; mkdir $W/out; cp "$(dirname "$0")"/../out/PhoneRemoteUnlock.dll $W/out/; cd $W
[ -d $WINEPREFIX ] || timeout 60 wineboot -i >/dev/null 2>&1
openssl ecparam -name prime256v1 -genkey -noout -out t.key; K=$(openssl ec -in t.key -pubout -outform DER 2>/dev/null | base64 -w0)
OLD=$(grep -o '!define VER "[0-9.]*' installer/setup.nsi | grep -o '[0-9.]*$')
b() { (cd pc; GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w -H windowsgui -X main.version=$1 -X main.updateBase=http://127.0.0.1:47878/ -X main.updateKey=$K" -o ../out/PhoneRemote.exe .); sed "s/!define VER \"$OLD/!define VER \"$1/" installer/setup.nsi > installer/t.nsi; (cd installer; makensis -V1 -DOUT=$W/$2 t.nsi); }
b 1.99.0 new.exe; b 1.98.0 old.exe
cp new.exe www/download/v1.99.0/PhoneRemoteSetup.exe; cp new.exe out/PhoneRemoteSetup.exe; echo a > out/PhoneRemote.apk; KEY=t.key release/make.sh 1.99.0 "Test" >/dev/null; cp out/update.json www/latest/download/
(cd www; exec python3 -m http.server 47878 --bind 127.0.0.1 >/dev/null 2>&1) & H=$!
L=$WINEPREFIX/drive_c/users/root/AppData/Local/PhoneRemote; ok() { [ "$1" = "$2" ] && echo "ok   $3" || echo "FAIL $3: $1"; }
api() { U=$(cat $L/url.txt); curl -s -m 5 --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/$1; }
up() { python3 -c 'import json,sys;print(json.load(sys.stdin)["update"].get(sys.argv[1]))' $1; }
reg() { wine reg query 'HKLM\Software\PhoneRemote' /v Version /reg:64 2>/dev/null | grep -o '1\.[0-9.]*'; }
rm -f $L/log.txt; for M in all me; do
  timeout 40 wine old.exe /S /MODE=$M; rm -f $L/url.txt; ok "$(reg)" 1.98.0 "$M: old version installed"
  D="$WINEPREFIX/drive_c/Program Files/Phone Remote"; [ $M = me ] && D="$WINEPREFIX/drive_c/users/root/AppData/Local/Programs/Phone Remote"
  (wine "$D/PhoneRemote.exe" --background >/dev/null 2>&1 &); for i in $(seq 40); do [ -s $L/url.txt ] && break; sleep .25; done
  api update-check >/dev/null; ok "$(api state | up next)" 1.99.0 "$M: new version found"
  O=$(cat $L/url.txt); api update >/dev/null; for i in $(seq 80); do N=$(cat $L/url.txt 2>/dev/null); [ -n "$N" ] && [ "$N" != "$O" ] && break; sleep .4; done
  sleep 1; ok "$(api state | up ver)" 1.99.0 "$M: updated and open again"; ok "$(reg)" 1.99.0 "$M: installed by the administrator part"; ok "$(api state | up next)" "" "$M: nothing newer"
  ok "$(ls $L/update 2>/dev/null | wc -l)" 0 "$M: setup file removed"; ok "$(cat $L/log.txt | grep -c "1.99.0 started")" $([ $M = all ] && echo 1 || echo 2) "$M: one start"
done
wineserver -k; kill $H $X; rm -f t.key

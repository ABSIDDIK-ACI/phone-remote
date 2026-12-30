#!/bin/bash
# Builds everything into out/. Needs Go, mingw-w64, nsis, a JDK and the Android SDK parts named in android/build.sh.
set -e; cd "$(dirname "$0")"; mkdir -p out
(cd pc && x86_64-w64-mingw32-windres app.rc -O coff -o rsrc_windows_amd64.syso && GOOS=windows GOARCH=amd64 go build -trimpath -ldflags "-s -w -H windowsgui" -o ../out/PhoneRemote.exe .)
(cd cp && x86_64-w64-mingw32-g++ -std=c++17 -O2 -Wall -Wextra -shared -static -s -o ../out/PhoneRemoteUnlock.dll provider.cpp provider.def -lole32 -luuid -lshlwapi -ladvapi32 -lsecur32 -lcredui)
(cd installer && makensis -V2 setup.nsi)
android/build.sh

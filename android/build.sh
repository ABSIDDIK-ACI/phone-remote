#!/bin/bash
# Builds PhoneRemote.apk. Needs a JDK and the Android 35 platform + build-tools (SDK), plus zxing core 3.5.3.
set -e; cd "$(dirname "$0")"; SDK=${SDK:-$HOME/sdk}; T=$SDK/android-15; P=$SDK/android-35/android.jar; Z=${ZXING:-$HOME/lib/zxing.jar}; K=${KEYSTORE:-release.keystore}; export KS_PASS=${KS_PASS:-$(cat keystore.pass 2>/dev/null || true)}; OUT=${OUT:-../out/PhoneRemote.apk}
rm -rf build; mkdir -p build/cls build/gen
$T/aapt2 compile --dir res -o build/res.zip
$T/aapt2 link -o build/a.apk -I $P --manifest AndroidManifest.xml -A assets --java build/gen build/res.zip
javac -nowarn -Xlint:-options --release 11 -cp $P:$Z -d build/cls $(find src build/gen -name '*.java') 2>&1 | grep -v '^Note\|^Picked' || true
test -f build/cls/com/phoneremote/app/MainActivity.class
$T/d8 --release --min-api 28 --lib $P --output build $(find build/cls -name '*.class') $Z 2>&1 | grep -v Picked || true
(cd build && zip -q a.apk classes.dex); $T/zipalign -f 4 build/a.apk build/b.apk
[ -n "$KS_PASS" ] || { echo "Set KS_PASS, or put the password of your signing key in android/keystore.pass."; exit 1; }
[ -f $K ] || keytool -genkeypair -keystore $K -storepass:env KS_PASS -alias p -keyalg RSA -keysize 3072 -validity 11000 -dname "CN=Phone Remote" 2>/dev/null
$T/apksigner sign --ks $K --ks-pass env:KS_PASS --out $OUT build/b.apk 2>&1 | grep -v Picked || true
$T/apksigner verify --min-sdk-version 28 $OUT 2>&1 | grep -v Picked || true; rm -f $OUT.idsig; ls -la $OUT

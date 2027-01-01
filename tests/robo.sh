#!/bin/bash
# Android tests; the Bluetooth one talks to the stand-in PC program.
: > /tmp/mvn.log; R0=$(cd "$(dirname "$0")/.." && pwd); rm -rf /tmp/robo; cp -r "$R0/tests/robo" /tmp/robo; sed -i "s|@ROOT@|$R0|" /tmp/robo/src/test/resources/com/android/tools/test_config.properties; cd /tmp/robo; rm -rf main; mkdir main; cp -r "$R0/android/src/com" "$R0/android/build/gen/com" main/
node "$R0/tests/relay.mjs" "$R0/pc/relay.js" > /tmp/relay.log 2>&1 & R=$!; sleep 3; rm -rf /tmp/dr; rm -rf /tmp/drf; mkdir -p /tmp/dr /tmp/drf/{pc,save}; PR_RELAY=ws://127.0.0.1:47990 PR_ROOT=/tmp/drf/pc PR_SAVE=/tmp/drf/save PR_LIMIT=5 PR_NOTES=/tmp/drf/notes PR_PORT=47900 timeout 170 /tmp/devpc /tmp/dr > /tmp/dr.log 2>&1 & sleep 1; U=$(grep -o 'http.*' /tmp/dr.log)
export PR_CODE=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"].replace("-",""))')
# The files test needs an unlocked PC, so it goes before the widget test.
# One code at a time is valid on the PC, so the two tests that pair run as separate parts.
M="${MVN:-mvn} -o -B test"
[ -n "$ONLY" ] && [ "$ONLY" != launch ] || timeout 90 $M -Dtest='LookTest,LaunchTest,BluetoothOnlyTest' > /tmp/mvn.log 2>&1
[ -n "$ONLY" ] && [ "$ONLY" != update ] || timeout 90 $M -Dtest=UpdateTest >> /tmp/mvn.log 2>&1
export PR_CODE5=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"].replace("-",""))')
[ -n "$ONLY" ] && [ "$ONLY" != notes ] || timeout 90 $M -Dtest=NotesTest >> /tmp/mvn.log 2>&1
export PR_CODE4=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"].replace("-",""))')
[ -n "$ONLY" ] && [ "$ONLY" != files ] || timeout 90 $M -Dtest=FilesTest >> /tmp/mvn.log 2>&1
export PR_URL=$U PR_CODE2=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"].replace("-",""))')
[ -n "$ONLY" ] && [ "$ONLY" != widget ] || timeout 90 $M -Dtest=WidgetTest >> /tmp/mvn.log 2>&1
export PR_CODE3=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"].replace("-",""))')
[ -n "$ONLY" ] && [ "$ONLY" != far ] || timeout 90 $M -Dtest=FarTest >> /tmp/mvn.log 2>&1
grep 'Tests run\|ERROR.*Test\|Assert\|expected' /tmp/mvn.log | head -30; grep 'over bluetooth' /tmp/dr.log; kill %2 $R

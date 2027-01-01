#!/bin/bash
# Sign-in after a restart, with stand-ins for Windows.
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; cd "$(dirname "$0")"; rm -rf /tmp/bt; mkdir /tmp/bt
javac -nowarn -cp ~/lib/json.jar -d /tmp/e2e ../android/src/com/phoneremote/app/{Proto,Pointer,Pad,Ws,Files,PcFile,Sync}.java com/phoneremote/app/*.java || exit 1; (cd ../pc && go build -o /tmp/devpc .) || exit 1
PR_RELAY=ws://127.0.0.1:1 PR_SHARE=/tmp/bt/rec PR_PORT=47931 timeout 50 /tmp/devpc /tmp/bt > /tmp/bt/a.log 2>&1 & A=$!; sleep 1.5; PR_SIGNIN=/tmp/bt/rec PR_PORT=47932 timeout 50 /tmp/devpc > /tmp/bt/s.log 2>&1 & S=$!; sleep 1
U=$(grep -o 'http.*' /tmp/bt/a.log); C=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"])')
java -cp /tmp/e2e:$HOME/lib/json.jar com.phoneremote.app.Boot 47931 $C "$U" 47932; kill $A $S

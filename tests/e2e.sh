#!/bin/bash
# Phone link code against the stand-in PC program.
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; cd "$(dirname "$0")"; javac -nowarn -cp ~/lib/json.jar -d /tmp/e2e ../android/src/com/phoneremote/app/{Proto,Pointer,Pad,Ws,Files,PcFile,Sync}.java com/phoneremote/app/*.java || exit 1; cd ../pc && go build -o /tmp/devpc . || exit 1; rm -rf /tmp/dv; mkdir /tmp/dv
PR_LIMIT=3 PR_PORT=47901 timeout 50 /tmp/devpc /tmp/dv > /tmp/dv.log 2>&1 & sleep 2; U=$(grep -o 'http.*' /tmp/dv.log)
C=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"])')
java -cp /tmp/e2e:$HOME/lib/json.jar com.phoneremote.app.E2E 47901 $C "$U"; kill %1

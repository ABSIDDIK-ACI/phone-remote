#!/bin/bash
# Copying, browsing and sync: the phone's file code against the stand-in PC program.
export LC_ALL=C.UTF-8; unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; cd "$(dirname "$0")"; rm -rf /tmp/fc /tmp/df; mkdir -p /tmp/fc /tmp/df/{cfg,pc,save}
javac -nowarn -cp ~/lib/json.jar -d /tmp/fc ../android/src/com/phoneremote/app/{Proto,Files,PcFile,Sync}.java com/phoneremote/app/FileCopy.java || exit 1; (cd ../pc && go build -o /tmp/devpc .) || exit 1
PR_OPEN=/tmp/df/open PR_OFFER=/tmp/df/offer PR_ROOT=/tmp/df/pc PR_SAVE=/tmp/df/save PR_PORT=47921 timeout 100 /tmp/devpc /tmp/df/cfg > /tmp/df/log 2>&1 & sleep 1.5; U=$(grep -o 'http.*' /tmp/df/log)
C=$(curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"])')
timeout 90 java -cp /tmp/fc:$HOME/lib/json.jar com.phoneremote.app.FileCopy 47921 $C "$U" /tmp/df/pc /tmp/df/save /tmp/df/phone /tmp/df/offer; R=$?; kill %1; exit $R

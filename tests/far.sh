#!/bin/bash
# Internet mode against the real relay code (needs miniflare 4 in /tmp/mf4).
unset JAVA_TOOL_OPTIONS _JAVA_OPTIONS; cd "$(dirname "$0")"; rm -f /tmp/cf.log
javac -nowarn -cp ~/lib/json.jar -d /tmp/e2e ../android/src/com/phoneremote/app/{Proto,Pointer,Pad,Ws,Files,PcFile,Sync}.java com/phoneremote/app/*.java || exit 1
(cd ../pc && go build -o /tmp/devpc .) || exit 1
node relay.mjs ../pc/relay.js > /tmp/relay.log 2>&1 & R=$!; for i in $(seq 40); do grep -q ready /tmp/relay.log && break; sleep .3; done
rm -rf /tmp/dv2; mkdir /tmp/dv2; PR_CFAPI=http://127.0.0.1:47991 PR_RELAY=ws://127.0.0.1:47990 PR_PORT=47902 timeout 60 /tmp/devpc /tmp/dv2 > /tmp/dv2.log 2>&1 & P=$!; sleep 3; U=$(grep -o 'http.*' /tmp/dv2.log)
api() { curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${U#*#}" ${U%/#*}/api/$1 -d "$2"; }
C=$(api pair | python3 -c 'import json,sys;print(json.load(sys.stdin)["code"])')
java -cp /tmp/e2e:$HOME/lib/json.jar com.phoneremote.app.Far 47902 $C "$U" off
echo "bad token:"; api relay bad-token-bad-token-bad; echo; for i in 1 2; do echo "setup $i:"; api relay good-token-good-token-good; echo; done; api state | head -c 600; echo
grep -E '^(GET|PUT|POST)' /tmp/cf.log; grep -c good-token /tmp/dv2/* /tmp/dv2.log
kill $P $R

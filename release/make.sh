#!/bin/bash
# Writes out/update.json, which tells the apps about a release. Publish it next to the two files.
# release/make.sh <version> "what is new" "another line"   KEY=release/update.key (never publish that key)
set -e; cd "$(dirname "$0")/.."; V=$1; shift
D=$(python3 - "$V" "${OUT:-out}" "$@" <<'P'
import sys,json,hashlib
f=lambda n:(lambda b:dict(size=len(b),sha=hashlib.sha256(b).hexdigest()))(open(sys.argv[2]+'/'+n,'rb').read())
print(json.dumps(dict(v=sys.argv[1],notes=sys.argv[3:],apk=f('PhoneRemote.apk'),exe=f('PhoneRemoteSetup.exe')),ensure_ascii=False),end='')
P
)
S=$(printf %s "$D" | openssl dgst -sha256 -sign ${KEY:-release/update.key} | base64 -w0)
D="$D" S="$S" python3 -c 'import os,json;print(json.dumps(dict(d=os.environ["D"],s=os.environ["S"])))' > ${OUT:-out}/update.json
echo "${OUT:-out}/update.json for $V"

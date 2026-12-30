#!/bin/bash
# Two Windows users signed in at once: only the one with the screen answers.
rm -rf /tmp/ua /tmp/ub /tmp/pr_inactive_*; mkdir /tmp/ua /tmp/ub; touch /tmp/pr_inactive_b
who() { for d in a b; do u=$(grep -o 'http.*' /tmp/u$d.log); curl -s --noproxy 127.0.0.1 -X POST -H "X-Token: ${u#*#}" ${u%/#*}/api/state | python3 -c 'import json,sys;print(repr(json.load(sys.stdin)["net"]),end=" ")'; done; ss -ltnp | grep -c :47920; }
PR_USER=a PR_PORT=47920 timeout 30 /tmp/devpc /tmp/ua > /tmp/ua.log 2>&1 & sleep .3; PR_USER=b PR_PORT=47920 timeout 30 /tmp/devpc /tmp/ub > /tmp/ub.log 2>&1 & sleep 2; who
touch /tmp/pr_inactive_a; rm /tmp/pr_inactive_b; sleep 3; who; touch /tmp/pr_inactive_b; rm /tmp/pr_inactive_a; sleep 3; who; rm -f /tmp/pr_inactive_*; kill %1 %2

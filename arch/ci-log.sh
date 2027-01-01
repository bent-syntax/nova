#!/bin/bash
# Puts the output of a test on the branch ci-log, where everybody can read it: ci-log.sh log.txt /tmp/arch.log [pictures]. For .github/workflows/arch.yml; several jobs do this at the same time.
name=$1 log=$2; shift 2
at=https://x-access-token:$TOKEN@github.com/$GITHUB_REPOSITORY
for i in 1 2 3 4 5 6 7 8; do
    rm -rf /tmp/out
    git clone -q --depth 1 -b ci-log "$at" /tmp/out 2> /dev/null || { git init -q -b ci-log /tmp/out; git -C /tmp/out remote add origin "$at"; }
    { echo "$GITHUB_SHA"; cat "$log" || echo 'it did not come to the test: see the steps before'; } > "/tmp/out/$name"
    for p in "$@"; do [ -f "$p" ] && cp "$p" "/tmp/out/${name%.txt}-$(basename "$p")"; done
    git -C /tmp/out add .
    git -C /tmp/out -c user.name=ci -c user.email=ci@localhost commit -q -m "$name of $GITHUB_SHA"
    git -C /tmp/out push -q origin ci-log && exit 0
    sleep $((RANDOM % 7 + 1))
done
exit 1

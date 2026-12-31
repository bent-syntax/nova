#!/bin/bash
# act.sh '<steps>' [what he said yes to]: does steps on the emulator through pc.py and prints how it went
cd "$(dirname "$0")"; rm -f did.json; printf '{"steps": %s, "ok": "%s"}' "$1" "$2" > act.tmp; mv act.tmp act.json
for i in $(seq 1 110); do [ -s did.json ] && break; sleep .3; done
PYTHONIOENCODING=utf-8 python -c "import json;o=json.load(open('did.json',encoding='utf-8'));t=o.pop('text','');print(o);print(t[:${3:-1200}])"

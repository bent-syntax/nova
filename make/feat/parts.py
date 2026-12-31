# Runs the checks of all parts in groups at the same time. usage: python parts.py [part ...]
import os, re, shutil, subprocess, sys, time
here = os.path.dirname(os.path.abspath(__file__)); root = os.path.join(here, "..", "..")
G = [["ui", "hands", "pc", "orca", "session", "screens", "cover", "overlay", "testscreen"], ["shell", "risk", "redact", "agent"], ["speaker", "sight", "look", "webcam", "reel", "face"], None]
want = sys.argv[1:]; src = [f for f in os.listdir(root) if f.endswith(".ratel") and f != "test_agent.ratel"]
names = [f[:-6] for f in src]; rest = [n for n in names if not any(g and n in g for g in G)]
G[3] = rest
runs = []
for i, g in enumerate(G):
    g = [n for n in g if not want or n in want]
    if not g: continue
    d = os.path.join(here, "t%d" % i); shutil.rmtree(d, ignore_errors=True); os.makedirs(d)
    for f in src:
        t = open(os.path.join(root, f), encoding="utf-8", newline="").read().replace("\r\n", "\n")
        if f[:-6] not in g: t = re.sub(r'(?ms)^test ".*?^}\n', "", t)
        open(os.path.join(d, f), "w", encoding="utf-8", newline="\n").write(t)
    data = os.path.join(d, "data"); shutil.copytree(os.path.join(here, "data"), data)
    o = open(os.path.join(here, "t%d.txt" % i), "w+", encoding="utf-8", errors="replace")
    runs.append((g, o, time.time(), subprocess.Popen([os.path.join(root, "..", "ratel", "ratel.exe"), "test", "nova.ratel"], cwd=d, stdout=o, stderr=subprocess.STDOUT, env={**os.environ, "NOVA_DATA": data})))
for g, o, t0, p in runs:
    p.wait(); o.seek(0); L = o.read().splitlines()
    bad = [i for i, l in enumerate(L) if re.match(r"(FAIL|WRONG|failed|not ok)", l)]
    print("%-28s %5.0f s  %s" % (",".join(g)[:28], time.time() - t0, L[-1] if L else "nothing"))
    for i in bad: print("   ", "\n    ".join(x[:200] for x in L[i:i + 4]))

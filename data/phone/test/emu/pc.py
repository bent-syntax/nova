"""A stand-in for Nova on the PC, for the test app on the emulator: python pc.py [port]. Commands come as files: act.json (steps to do), event.json ({"kind", "text"}). Never the real Nova: pairing would replace the user's phone.
What the app sends is kept beside this file: said.json (query and sizes), said.jpg, did.json, did.jpg, train<N>.raw."""
import base64, http.server, json, os, re, sys, threading, time
here = os.path.dirname(os.path.abspath(__file__)); port = int(sys.argv[1]) if len(sys.argv) > 1 else 18779
src = open(os.path.join(here, "../../../../hands.ratel"), encoding="utf-8").read()
def lit(name): return "".join(re.findall(r"`([^`]*)`", re.search(r"(?ms)^let %s = (.*?)\n(?=let |//|fn )" % name, src)[1]))
PAYS, GONE = lit("HANDS_PAYS_WORDS"), lit("HANDS_GONE_WORDS")
RULES = {"ask": "(?:%s)|(?:%s%s" % (PAYS, GONE, re.search(r'HANDS_GONE_WORDS \+ `(.*?)`', src)[1]), "ask_apps": lit("HANDS_PHONE_APPS"), "private": lit("HANDS_PHONE_PRIVATE")}
def take(name):
    p = os.path.join(here, name)
    try: t = open(p, encoding="utf-8").read(); os.remove(p); return json.loads(t)
    except (OSError, ValueError): return None
def put(name, b): open(os.path.join(here, name), "wb").write(b)
class H(http.server.BaseHTTPRequestHandler):
    turn = tries = 0
    def log_message(self, *a): pass
    def answer(self, o, code=200): b = json.dumps(o).encode(); self.send_response(code); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_GET(self):
        if not self.path.startswith("/events"): return self.answer({}, 404)
        H.turn = mine = H.turn + 1        # only the newest request waits, as in phone.ratel
        for _ in range(400):
            if mine != H.turn: break
            a, e = take("act.json"), take("event.json"); n = int(time.time() * 1000)
            if a: return self.answer({"events": [{"n": n, "kind": "act", "heard": str(n), "text": json.dumps({**RULES, **a}), "wav": ""}]})
            if e: return self.answer({"events": [{"n": n, "heard": "", "wav": "", **e}]})
            time.sleep(.1)
        self.answer({"events": []})
    def do_POST(self):
        b = self.rfile.read(int(self.headers["Content-Length"])); p = self.path
        if p == "/wake": return self.answer({"go": True})
        if p.startswith("/train"):         # three sentences; the second one is refused the first time
            i = int(p.split("i=")[1]); put("train%d.raw" % i, b); H.tries = 0 if i < 0 else H.tries + 1
            if i < 0: time.sleep(4); return self.answer({"lines": ["Hey Nova, zet het licht in de woonkamer aan.", "Morgen ga ik met de fiets naar de winkel.", "What is the weather going to be like tomorrow?"]})
            return self.answer({"again": "Je sprak te kort."} if H.tries == 2 else {"next": i + 1} if i < 2 else {"done": "Klaar. Ik herken je nu ook op je telefoon."})
        if p.startswith("/say"):
            j = int(re.search(r"jpeg=(\d+)", p)[1]); put("said.jpg", b[len(b) - j:]); put("said.json", json.dumps({"path": p, "sound": len(b) - j, "jpeg": j}).encode())
        if p.startswith("/did"):
            o = json.loads(b); put("did.jpg", base64.b64decode(o.pop("jpeg", ""))); put("did.json", json.dumps(o, ensure_ascii=False).encode())
        self.answer({})
http.server.ThreadingHTTPServer(("127.0.0.1", port), H).serve_forever()

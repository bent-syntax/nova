"""Small Nova for when the PC is off: runs on the home server. POST /text (X-Token, JSON {"text"}) -> {"text"}. Talks and searches the web only: no lamps, no phone control."""
import hmac, http.server, json, os, shutil, subprocess, threading, time
here = os.path.dirname(os.path.abspath(__file__)); TOKEN = open(os.path.join(here, "token.txt")).read().strip(); assert TOKEN
CLAUDE = shutil.which("claude"); one = threading.Lock(); past = []
RULES = "You are Nova, a friendly voice assistant on a phone. Your answer is read aloud: Dutch, at most three short sentences, no markup or links. The user's own computer is off: you can talk and search the web, but not control lamps, the computer or the phone; say so when asked. The text comes from speech recognition and can hold mistakes."
class H(http.server.BaseHTTPRequestHandler):
    timeout = 20
    def log_message(self, *a): pass
    def answer(self, code, o): b = json.dumps(o).encode(); self.send_response(code); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b)
    def do_POST(self):
        n = int(self.headers.get("Content-Length") or 0)
        if not hmac.compare_digest(self.headers.get("X-Token", "").encode(), TOKEN.encode()): return self.answer(403, {})
        if self.path != "/text" or not 0 < n < 20000: return self.answer(404, {})
        text = json.loads(self.rfile.read(n))["text"]
        with one:
            past[:] = [p for p in past if time.time() - p[0] < 600][-6:]
            ask = "".join("User: %s\nNova: %s\n" % p[1:] for p in past) + "User: " + text + "\nNova:"
            try: r = subprocess.run([CLAUDE, "-p", "--model", "haiku", "--tools", "WebSearch", "--allowedTools", "WebSearch", "--system-prompt", RULES], input=ask, capture_output=True, text=True, encoding="utf-8", timeout=60, cwd=here, creationflags=0x08000000); said = r.stdout.strip() if r.returncode == 0 else ""
            except subprocess.TimeoutExpired: said = ""
            if said: past.append((time.time(), text, said))
        self.answer(200, {"text": said or "Dat is niet gelukt."})
http.server.ThreadingHTTPServer(("0.0.0.0", 18770), H).serve_forever()

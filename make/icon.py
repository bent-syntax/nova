# usage: python icon.py nova.jpeg : makes ..\nova.ico and the grey ..\nova-off.ico from her picture of herself (800x800), without the background.
import os, sys
from PIL import Image, ImageDraw, ImageEnhance
here = os.path.dirname(os.path.abspath(__file__)); k = 4
im = Image.open(sys.argv[1]).convert("RGB"); assert im.size == (800, 800)
m = Image.new("L", (800 * k, 800 * k)); d = ImageDraw.Draw(m)
def round_(x, y, r): d.ellipse([(x - r) * k, (y - r) * k, (x + r) * k, (y + r) * k], fill=255)
round_(400, 380, 199); round_(486, 580, 25)
P = [(482, 498), (597, 478), (622, 636), (507, 655)]      # the middles of the round corners of the note
d.polygon([(x * k, y * k) for x, y in P], fill=255); d.line([(x * k, y * k) for x, y in P + P[:2]], fill=255, width=22 * k)
for x, y in P: round_(x, y, 11)
im.putalpha(m.resize(im.size, Image.LANCZOS)); im = im.crop((174, 178, 664, 668))
S = [16, 20, 24, 32, 40, 48, 64, 256]
def save(p, name): p.resize((256, 256), Image.LANCZOS).save(os.path.join(here, "..", name), sizes=[(s, s) for s in S], append_images=[p.resize((s, s), Image.LANCZOS) for s in S[:-1]])
save(im, "nova.ico")
g = ImageEnhance.Brightness(im.convert("L")).enhance(0.8).convert("RGB"); g.putalpha(im.getchannel("A")); save(g, "nova-off.ico")
if len(sys.argv) > 2:      # a sheet to look at
    o = Image.new("RGB", (1100, 560), (32, 32, 32)); x = 10
    for p in (im, g):
        for s in (16, 20, 24, 32): t = p.resize((s, s), Image.LANCZOS); o.paste(t, (x, 10), t); b = t.resize((s * 4, s * 4), Image.NEAREST); o.paste(b, (x, 50), b); x += s * 4 + 10
    t = im.resize((360, 360)); o.paste(t, (10, 190), t); o.save(sys.argv[2])

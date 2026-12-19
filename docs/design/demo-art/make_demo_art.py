"""Made-up poster and backdrop art for the public demo ("demo-public"). Every title is invented and every image is
drawn here: gradients, simple shapes and the title in the app's own font. No real artwork, logos or photos."""
import os, math, random
from PIL import Image, ImageDraw, ImageFont, ImageFilter
ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..'))
# 1.37: the made-up art ships in release builds (Look around first); the public-domain film's art stays debug-only.
OUT = os.path.join(ROOT, 'app/src/main/assets/preview/art')
OUT_DEBUG = os.path.join(ROOT, 'app/src/debug/assets/public')
FONT = os.path.join(ROOT, 'app/src/main/res/font/inter_extrabold.ttf')
FONT2 = os.path.join(ROOT, 'app/src/main/res/font/inter_medium.ttf')
os.makedirs(OUT, exist_ok=True)
os.makedirs(OUT_DEBUG, exist_ok=True)

MOVIES = ["Lumen Drift", "Harbor of Kites", "Ninth Inning Static", "Copperline", "Paper Satellites", "The Quiet Orbit",
          "Saltwater Ledger", "Glasshouse Hollow", "Northbound Lanterns", "Tidewater Cartographers", "Velvet Switchyard", "Ember Atlas"]
# Public domain film used to test online subtitles (its real title, locally drawn art).
PUBLIC_DOMAIN = ["Night of the Living Dead"]
SHOWS = ["Station Twelve Nights", "The Alder Street Files", "Overtime Kitchen", "Comet Season", "Lighthouse Radio", "Field Notes from Orion"]
PALETTES = [((20, 34, 74), (200, 90, 60)), ((10, 40, 50), (60, 190, 170)), ((40, 16, 60), (240, 170, 70)), ((12, 18, 30), (120, 160, 255)),
            ((50, 20, 20), (250, 120, 90)), ((16, 40, 24), (180, 220, 110)), ((30, 26, 52), (210, 120, 230)), ((8, 24, 44), (250, 210, 120))]

def slug(t): return ''.join(ch.lower() if ch.isalnum() else '_' for ch in t).strip('_')

def art(title, w, h, seed, poster):
    rnd = random.Random(seed)
    c1, c2 = PALETTES[seed % len(PALETTES)]
    im = Image.new('RGB', (w, h))
    px = im.load()
    for y in range(h):
        f = y / h
        for x in range(w):
            g = f * 0.8 + (x / w) * 0.2
            px[x, y] = tuple(int(c1[i] + (c2[i] - c1[i]) * g * 0.55) for i in range(3))
    layer = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    for _ in range(5):  # soft abstract shapes
        r = rnd.randint(w // 8, w // 2)
        cx, cy = rnd.randint(0, w), rnd.randint(0, int(h * 0.7))
        col = tuple(min(255, int(v * 1.2)) for v in c2) + (rnd.randint(40, 90),)
        d.ellipse((cx - r, cy - r, cx + r, cy + r), fill=col)
    layer = layer.filter(ImageFilter.GaussianBlur(w // 40))
    im = Image.alpha_composite(im.convert('RGBA'), layer)
    d = ImageDraw.Draw(im)
    # horizon line and a small sun: reads as "a picture" without depicting anything real
    hy = int(h * (0.62 if poster else 0.7))
    d.rectangle((0, hy, w, h), fill=tuple(int(v * 0.45) for v in c1) + (255,))
    d.ellipse((w * 0.62, hy - w * 0.12, w * 0.62 + w * 0.16, hy + w * 0.04), fill=c2 + (255,))
    if poster:
        size = int(w * 0.13)
        font = ImageFont.truetype(FONT, size)
        words, lines, line = title.split(), [], ''
        for wd in words:
            test = (line + ' ' + wd).strip()
            if d.textlength(test, font=font) > w * 0.84 and line: lines.append(line); line = wd
            else: line = test
        lines.append(line)
        y = int(h * 0.70)
        for ln in lines:
            tw = d.textlength(ln, font=font); d.text(((w - tw) / 2, y), ln, font=font, fill=(250, 250, 250)); y += int(size * 1.1)
        small = ImageFont.truetype(FONT2, int(w * 0.035))
        tag = "A CATS EYE DEMO TITLE"
        tw = d.textlength(tag, font=small); d.text(((w - tw) / 2, h * 0.06), tag, font=small, fill=(235, 235, 235))
    return im.convert('RGB')

for i, t in enumerate(MOVIES):
    art(t, 600, 900, i, True).save(os.path.join(OUT, f'm_{slug(t)}.jpg'), quality=82)
    art(t, 1280, 720, i, False).save(os.path.join(OUT, f'b_{slug(t)}.jpg'), quality=80)
for i, t in enumerate(PUBLIC_DOMAIN):
    art(t, 600, 900, 50 + i, True).save(os.path.join(OUT_DEBUG, f'm_{slug(t)}.jpg'), quality=82)
    art(t, 1280, 720, 50 + i, False).save(os.path.join(OUT_DEBUG, f'b_{slug(t)}.jpg'), quality=80)
for i, t in enumerate(SHOWS):
    art(t, 600, 900, 100 + i, True).save(os.path.join(OUT, f's_{slug(t)}.jpg'), quality=82)
    art(t, 1280, 720, 100 + i, False).save(os.path.join(OUT, f'b_{slug(t)}.jpg'), quality=80)
print(len(os.listdir(OUT)), "files")
# 1.37: the release allowlist of every preview asset and clip (release.sh checks the APK against it).
import subprocess, sys
subprocess.run([sys.executable, os.path.join(ROOT, 'tools/preview_assets.py'), '--write'], check=True)
